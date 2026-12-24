package dev.tkachuk.adnet.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Facts that have to stand in more than one file of the build, and that nothing else compares. */
class BuildFilesTest {

    /** One that is not built here. */
    private static final String FOREIGN_IMAGE = "image: (?!ad-network/)";

    private final String pom = read("pom.xml");
    private final String compose = read("compose.yaml");

    /** Or the integration tests would prove something about other databases than those that run. */
    @Test
    void testsUseTheSameServersAsTheStack() {
        Set<String> tested = found(pom, "<[a-z]+\\.image>([^<$]+)</");
        Set<String> run = found(compose, FOREIGN_IMAGE + "([^@\\s]+)");
        assertThat(run).hasSize(3).isEqualTo(tested);
    }

    /** A tag can lead to another image tomorrow, and a digest cannot. Kafka's is there twice, and both must agree. */
    @Test
    void imagesOfOthersAreNamedByTheirDigest() {
        assertThat(found(compose, FOREIGN_IMAGE + "(\\S+)"))
                .hasSize(3)
                .allMatch(image -> image.matches(".+@sha256:[0-9a-f]{64}"));
        String dockerfile = read("Dockerfile");
        Set<String> stages = found(dockerfile, "(?m)^FROM \\S+ AS (\\S+)$");
        assertThat(found(dockerfile, "(?m)^FROM (\\S+)"))
                .filteredOn(image -> !stages.contains(image))
                .hasSize(3)
                .allMatch(image -> image.matches(".+:.+@sha256:[0-9a-f]{64}"));
    }

    @Test
    void thereIsOneVersion() {
        String version = found(pom, "<artifactId>ad-network</artifactId>\\s*<version>([^<]+)<")
                .iterator()
                .next();
        assertThat(found(compose, "\\$\\{VERSION:-([^}]+)}")).containsExactly(version);
        assertThat(found(read("native/CMakeLists.txt"), "project\\(\\S+ VERSION (\\S+)"))
                .containsExactly(version);
    }

    @Test
    void theTopicsAreMadeUnderTheirNames() {
        String script = read("deploy/kafka/topics.sh");
        assertThat(found(script, "(?m)^topic (\\S+)")).containsExactlyInAnyOrder(Topics.CAMPAIGNS, Topics.EVENTS);
        assertThat(found(script, "(?m)^topic (\\S+) .*cleanup\\.policy=compact"))
                .as("only the campaigns keep the newest version of each")
                .containsExactly(Topics.CAMPAIGNS);
    }

    /** scripts/secrets.sh makes what stands in .env.example. */
    @Test
    void everySecretOfTheStackIsMade() {
        assertThat(found(compose, "\\$\\{([A-Z_]+):\\?")).isEqualTo(found(read(".env.example"), "(?m)^([A-Z_]+)=$"));
    }

    private static Set<String> found(String text, String regex) {
        return Pattern.compile(regex)
                .matcher(text)
                .results()
                .map(match -> match.group(1))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static String read(String file) {
        try {
            return Files.readString(Path.of("..", file));
        } catch (IOException e) {
            throw new AssertionError(file + " cannot be read", e);
        }
    }
}
