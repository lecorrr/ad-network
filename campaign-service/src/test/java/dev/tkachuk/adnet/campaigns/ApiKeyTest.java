package dev.tkachuk.adnet.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.HexFormat;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ApiKeyTest {

    @Test
    void has256RandomBits() {
        assertThat(ApiKey.random().value()).matches("[A-Za-z0-9_-]{43}");
        assertThat(Stream.generate(() -> ApiKey.random().value()).limit(100)).doesNotHaveDuplicates();
    }

    /** The example of the standard, FIPS 180-2. */
    @Test
    void isHashedWithSha256() {
        assertThat(HexFormat.of().formatHex(new ApiKey("abc").hash()))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void matchesOnlyItself() {
        ApiKey key = ApiKey.random();
        assertThat(key.matches(new ApiKey(key.value()))).isTrue();
        assertThat(key.matches(new ApiKey(key.value() + "a"))).isFalse();
    }

    @Test
    void doesNotShowItself() {
        assertThat(new ServiceSettings(
                                new ApiKey("a".repeat(32)),
                                new ApiKey("b".repeat(32)),
                                new ServiceSettings.ClickHouse(
                                        URI.create("http://clickhouse:8123"),
                                        "adnet",
                                        "reports",
                                        new ApiKey("hidden"),
                                        Duration.ofSeconds(1)))
                        .toString())
                .doesNotContain("aaa", "bbb", "hidden");
    }
}
