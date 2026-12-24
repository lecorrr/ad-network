package dev.tkachuk.adnet.campaigns;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The advertisers in PostgreSQL. */
@Repository
class AdvertiserRepository {

    private final JdbcClient jdbc;

    AdvertiserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Advertiser insert(String name, ApiKey key) {
        int id = jdbc.sql("INSERT INTO advertisers (name, key_hash) VALUES (:name, :hash) RETURNING id")
                .param("name", name)
                .param("hash", key.hash())
                .query(Integer.class)
                .single();
        return new Advertiser(id, name);
    }

    Optional<Advertiser> findByKey(ApiKey key) {
        return jdbc.sql("SELECT id, name FROM advertisers WHERE key_hash = :hash")
                .param("hash", key.hash())
                .query((row, number) -> new Advertiser(row.getInt("id"), row.getString("name")))
                .optional();
    }
}
