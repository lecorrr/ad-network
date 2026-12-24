package dev.tkachuk.adnet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EnvironmentTest {

    @Test
    void readsWhatIsSetAndTakesTheDefaultForTheRest() {
        Environment environment = new Environment(
                "APP_", Map.of("APP_NAME", " a b ", "APP_COUNT", "3", "APP_FILE", "/data/x", "APP_KEY", "hidden"));
        assertThat(environment.text("NAME", null)).isEqualTo("a b");
        assertThat(environment.text("OTHER", "default")).isEqualTo("default");
        assertThat(environment.number("COUNT", "1", 1, 3)).isEqualTo(3);
        assertThat(environment.path("FILE")).isEqualTo(Path.of("/data/x"));
        assertThat(environment.path("NO_FILE")).isNull();
        assertThat(environment.secret("KEY").value()).isEqualTo("hidden");
        assertThat(environment.secret("KEY").toString()).doesNotContain("hidden");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void namesAVariableThatIsMissing(String value) {
        Environment environment = new Environment("APP_", Map.of("APP_NAME", value));
        assertThatThrownBy(() -> environment.text("NAME", null)).hasMessage("APP_NAME is not set");
        assertThatThrownBy(() -> environment.secret("KEY")).hasMessage("APP_KEY is not set");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "4", "three", "1.5"})
    void namesANumberThatIsWrong(String value) {
        Environment environment = new Environment("APP_", Map.of("APP_COUNT", value));
        assertThatThrownBy(() -> environment.number("COUNT", "1", 1, 3)).hasMessageStartingWith("APP_COUNT is wrong: ");
    }

    @Test
    void takesTheAddressOfAWebServer() {
        Environment environment = new Environment("APP_", Map.of("APP_URL", "https://ads.example:8443"));
        assertThat(environment.webAddress("URL")).isEqualTo(URI.create("https://ads.example:8443"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ads.example",
                "ftp://ads.example",
                "https://ads.example/",
                "https://ads.example?a=b",
                "https:///v1",
                "https://a b"
            })
    void refusesWhatIsNotTheAddressOfAWebServer(String value) {
        Environment environment = new Environment("APP_", Map.of("APP_URL", value));
        assertThatThrownBy(() -> environment.webAddress("URL")).hasMessageStartingWith("APP_URL is wrong: ");
    }

    @Test
    void refusesAVariableThatNobodyReads() {
        Environment environment = new Environment("APP_", Map.of("APP_NAME", "a", "APP_NMAE", "b", "PATH", "/bin"));
        environment.text("NAME", null);
        assertThatThrownBy(environment::rejectOthers)
                .hasMessage("nobody reads [APP_NMAE]; the names that are read are [APP_NAME]");
    }
}
