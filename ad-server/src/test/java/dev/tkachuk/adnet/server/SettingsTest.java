package dev.tkachuk.adnet.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SettingsTest {

    private static final String KEY = "a".repeat(43) + "=";

    private final Map<String, String> environment = new HashMap<>(Map.of(
            "PATH", "/usr/bin",
            "ADSERVER_PUBLIC_URL", "https://ads1.example",
            "ADSERVER_TICKET_KEY", KEY,
            "ADSERVER_KAFKA", "kafka:9092",
            "ADSERVER_CAMPAIGN_SERVICE", "http://campaigns:8080",
            "ADSERVER_LOAN_KEY", "loan-secret"));

    @Test
    void takesWhatIsSetAndDefaultsForTheRest() {
        environment.put("ADSERVER_NUMBER", "12");
        environment.put("ADSERVER_MODEL_FILE", "/data/model.bin");
        environment.put("ADSERVER_COUNTRY_HEADER", "CF-IPCountry");
        Settings settings = Settings.from(environment);
        assertThat(settings.number()).isEqualTo(12);
        assertThat(settings.address()).isEqualTo("127.0.0.1");
        assertThat(settings.port()).isEqualTo(8081);
        assertThat(settings.adminPort()).isEqualTo(8082);
        assertThat(settings.loops()).isBetween(1, 16);
        assertThat(settings.campaignService()).isEqualTo(URI.create("http://campaigns:8080"));
        assertThat(settings.modelFile()).isEqualTo(Path.of("/data/model.bin"));
        assertThat(settings.scorerLibrary()).isNull();
        assertThat(settings.countryHeader()).isEqualTo("cf-ipcountry");
        assertThat(settings.newSeal()).isNotNull();
    }

    @Test
    void keepsSecretsOutOfLogs() {
        assertThat(Settings.from(environment).toString()).doesNotContain(KEY).doesNotContain("loan-secret");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUBLIC_URL", "TICKET_KEY", "KAFKA", "CAMPAIGN_SERVICE", "LOAN_KEY"})
    void saysWhichVariableIsMissing(String name) {
        environment.remove("ADSERVER_" + name);
        assertThatThrownBy(() -> Settings.from(environment)).hasMessage("ADSERVER_" + name + " is not set");
        environment.put("ADSERVER_" + name, "  ");
        assertThatThrownBy(() -> Settings.from(environment)).hasMessage("ADSERVER_" + name + " is not set");
    }

    @ParameterizedTest
    @CsvSource({
        "NUMBER, 1024",
        "NUMBER, -1",
        "PORT, http",
        "PORT, 65536",
        "LOOPS, 0",
        "LOOPS, 17",
        "PUBLIC_URL, ads.example",
        "PUBLIC_URL, ftp://ads.example",
        "PUBLIC_URL, https://ads.example/",
        "PUBLIC_URL, https://ads.example?a=b",
        "PUBLIC_URL, https:///v1",
        "TICKET_KEY, dG9vIHNob3J0",
        "TICKET_KEY, not base64!",
        "COUNTRY_HEADER, x country",
        "UNTRAINED_CLICK_RATE, 0",
        "UNTRAINED_CLICK_RATE, 1",
        "UNTRAINED_CLICK_RATE, NaN",
        "LOWEST_PRICE_MICROS, 0",
        "REMEMBERED_VIEWS, 10",
    })
    void saysWhichVariableIsWrong(String name, String value) {
        environment.put("ADSERVER_" + name, value);
        assertThatThrownBy(() -> Settings.from(environment)).hasMessageStartingWith("ADSERVER_" + name + " is wrong: ");
    }

    @Test
    void refusesAVariableThatNobodyReads() {
        environment.put("ADSERVER_LOPS", "4");
        assertThatThrownBy(() -> Settings.from(environment))
                .hasMessageContaining("nobody reads [ADSERVER_LOPS]")
                .hasMessageContaining("ADSERVER_LOOPS");
    }
}
