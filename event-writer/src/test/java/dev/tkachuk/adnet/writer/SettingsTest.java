package dev.tkachuk.adnet.writer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SettingsTest {

    private final Map<String, String> variables = new HashMap<>(Map.of(
            "EVENTWRITER_KAFKA", "kafka:9092",
            "EVENTWRITER_CLICKHOUSE", "http://clickhouse:8123",
            "EVENTWRITER_PASSWORD", "hidden"));

    @Test
    void needsThreeAndHasDefaultsForTheRest() {
        Settings settings = Settings.from(variables);
        assertThat(settings.clickHouse()).isEqualTo(URI.create("http://clickhouse:8123"));
        assertThat(settings.database()).isEqualTo("adnet");
        assertThat(settings.batchWait()).isEqualTo(Duration.ofSeconds(1));
        assertThat(settings.toString()).doesNotContain("hidden");
    }

    @ParameterizedTest
    @CsvSource({"DATABASE, a;b", "DATABASE, 1a", "BATCH_EVENTS, 0", "BATCH_EVENTS, 1000001", "BATCH_MILLIS, 0"})
    void saysWhichVariableIsWrong(String name, String value) {
        variables.put("EVENTWRITER_" + name, value);
        assertThatThrownBy(() -> Settings.from(variables))
                .hasMessageStartingWith("EVENTWRITER_" + name + " is wrong: ");
    }
}
