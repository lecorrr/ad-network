package dev.tkachuk.adnet.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SettingsTest {

    private final Map<String, String> variables = new HashMap<>(Map.of(
            "SIM_CAMPAIGN_SERVICE", "http://campaign-service:8080",
            "SIM_OPERATOR_KEY", "hidden",
            "SIM_AD_SERVERS", "http://ads1:8081, http://ads2:8081"));

    @Test
    void readsTheVariables() {
        Settings settings = Settings.from(variables);
        assertThat(settings.adServers())
                .containsExactly(URI.create("http://ads1:8081"), URI.create("http://ads2:8081"));
        assertThat(settings.visitsPerSecond()).isEqualTo(200);
        assertThat(settings.toString()).doesNotContain("hidden");
    }

    @ParameterizedTest
    @CsvSource({
        "AD_SERVERS, ads1:8081",
        "AD_SERVERS, ''",
        "VISITS_PER_SECOND, 0",
        "CLICK_BOOST, NaN",
        "CLICK_BOOST, 6",
        "SEKONDS, 5",
    })
    void saysWhichVariableIsWrong(String name, String value) {
        variables.put("SIM_" + name, value);
        assertThatThrownBy(() -> Settings.from(variables)).hasMessageContaining("SIM_" + name);
    }
}
