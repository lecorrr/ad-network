package dev.tkachuk.adnet.writer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class MigrationsTest {

    @Test
    void forgetsNoFile() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/clickhouse"))) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .containsExactlyInAnyOrderElementsOf(Migrations.FILES);
        }
        assertThat(Migrations.FILES).isSorted();
    }

    /** ClickHouse has no transactions for them, so a file that failed in the middle begins again. */
    @Test
    void everyStatementCanBeRepeated() throws IOException {
        for (String file : Migrations.FILES) {
            assertThat(Migrations.statements(Migrations.read(file)))
                    .as(file)
                    .isNotEmpty()
                    .allSatisfy(statement -> assertThat(statement).contains("IF NOT EXISTS"));
        }
    }

    @Test
    void splitsAFileIntoStatements() {
        assertThat(Migrations.statements("-- one; two\nCREATE a (\n  -- a comment\n  b 'x;y'\n);\n\nCREATE c;"))
                .isEqualTo(List.of("CREATE a (\n\n  b 'x;y'\n)", "CREATE c"));
    }
}
