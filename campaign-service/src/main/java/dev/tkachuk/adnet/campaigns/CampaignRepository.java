package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

/** The campaigns in PostgreSQL. Whoever asks for an advertiser's campaign has to say whose it is. */
@Repository
class CampaignRepository {

    /** Any number does that nothing else in this database uses for an advisory lock. */
    private static final long PUBLISHING_LOCK = 698_074;

    private static final String COLUMNS = """
            id, advertiser_id, version, published_version, changed_at, name, active, bid_micros, daily_budget_micros,
            countries, devices, keywords, hours, views_per_user_and_day, title, text, landing_url
            """;

    private final JdbcClient jdbc;

    CampaignRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    int insert(int advertiserId, CampaignTerms terms) {
        return withTerms("""
                        INSERT INTO campaigns (advertiser_id, name, active, bid_micros, daily_budget_micros, countries,
                            devices, keywords, hours, views_per_user_and_day, title, text, landing_url)
                        VALUES (:advertiser, :name, :active, :bid, :budget, :countries,
                            :devices, :keywords, :hours, :views, :title, :text, :landingUrl)
                        RETURNING id
                        """, terms)
                .param("advertiser", advertiserId)
                .query(Integer.class)
                .single();
    }

    /** False if the advertiser has no such campaign, or not in this version any more. */
    boolean update(int advertiserId, int id, long version, CampaignTerms terms) {
        return withTerms("""
                        UPDATE campaigns
                        SET version = version + 1, changed_at = now(), name = :name, active = :active, bid_micros = :bid,
                            daily_budget_micros = :budget, countries = :countries, devices = :devices,
                            keywords = :keywords, hours = :hours, views_per_user_and_day = :views, title = :title,
                            text = :text, landing_url = :landingUrl
                        WHERE id = :id AND advertiser_id = :advertiser AND version = :version
                        """, terms)
                        .param("advertiser", advertiserId)
                        .param("id", id)
                        .param("version", version)
                        .update()
                == 1;
    }

    Optional<Campaign> find(int advertiserId, int id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM campaigns WHERE id = :id AND advertiser_id = :advertiser")
                .param("id", id)
                .param("advertiser", advertiserId)
                .query((row, number) -> campaign(row))
                .optional();
    }

    /** The next campaigns after this id, in the order they were made. */
    List<Campaign> list(int advertiserId, int afterId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS
                        + " FROM campaigns WHERE advertiser_id = :advertiser AND id > :after ORDER BY id LIMIT :limit")
                .param("advertiser", advertiserId)
                .param("after", afterId)
                .param("limit", limit)
                .query((row, number) -> campaign(row))
                .list();
    }

    /**
     * True if this transaction may publish. Only one may at a time, or an older version could reach the topic after a
     * newer one, and the topic keeps what came last.
     */
    boolean lockPublishing() {
        return jdbc.sql("SELECT pg_try_advisory_xact_lock(:lock)")
                .param("lock", PUBLISHING_LOCK)
                .query(Boolean.class)
                .single();
    }

    List<CampaignMessage> unpublished(int limit) {
        return jdbc.sql("SELECT " + COLUMNS
                        + " FROM campaigns WHERE published_version < version ORDER BY id LIMIT :limit")
                .param("limit", limit)
                .query((row, number) ->
                        terms(row).toMessage(row.getInt("id"), row.getInt("advertiser_id"), row.getLong("version")))
                .list();
    }

    /** A campaign that was changed in the meantime has a newer version by now, and stays unpublished. */
    void markPublished(List<CampaignMessage> campaigns) {
        jdbc.sql("""
                        UPDATE campaigns SET published_version = sent.version
                        FROM unnest(:ids, :versions) AS sent (id, version)
                        WHERE campaigns.id = sent.id
                        """)
                .param("ids", campaigns.stream().mapToInt(CampaignMessage::id).toArray())
                .param(
                        "versions",
                        campaigns.stream().mapToLong(CampaignMessage::version).toArray())
                .update();
    }

    private StatementSpec withTerms(String sql, CampaignTerms terms) {
        return jdbc.sql(sql)
                .param("name", terms.name())
                .param("active", terms.active())
                .param("bid", terms.bidMicros())
                .param("budget", terms.dailyBudgetMicros())
                .param("countries", terms.countries().stream().sorted().toArray(String[]::new))
                .param(
                        "devices",
                        terms.devices().stream().sorted().map(Device::name).toArray(String[]::new))
                .param("keywords", terms.keywords().stream().sorted().toArray(String[]::new))
                .param(
                        "hours",
                        terms.hours().stream()
                                .mapToInt(Integer::intValue)
                                .sorted()
                                .toArray())
                .param("views", terms.viewsPerUserAndDay())
                .param("title", terms.title())
                .param("text", terms.text())
                .param("landingUrl", terms.landingUrl());
    }

    private static Campaign campaign(ResultSet row) throws SQLException {
        long version = row.getLong("version");
        return new Campaign(
                row.getInt("id"),
                version,
                row.getLong("published_version") == version,
                row.getObject("changed_at", OffsetDateTime.class).toInstant(),
                terms(row));
    }

    private static CampaignTerms terms(ResultSet row) throws SQLException {
        return new CampaignTerms(
                row.getString("name"),
                row.getBoolean("active"),
                row.getLong("bid_micros"),
                row.getLong("daily_budget_micros"),
                Set.of((String[]) row.getArray("countries").getArray()),
                Arrays.stream((String[]) row.getArray("devices").getArray())
                        .map(Device::valueOf)
                        .collect(Collectors.toSet()),
                Set.of((String[]) row.getArray("keywords").getArray()),
                Set.of((Integer[]) row.getArray("hours").getArray()),
                row.getInt("views_per_user_and_day"),
                row.getString("title"),
                row.getString("text"),
                row.getString("landing_url"));
    }
}
