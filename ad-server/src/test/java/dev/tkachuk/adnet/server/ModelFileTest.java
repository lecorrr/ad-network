package dev.tkachuk.adnet.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.engine.ModelWeights;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelFileTest {

    @TempDir
    private Path folder;

    private Path path;
    private ModelFile file;

    @BeforeEach
    void open() {
        path = folder.resolve("model.bin");
        file = new ModelFile(path);
    }

    @Test
    void readsEachModelOnce() throws IOException {
        assertThat(file.readIfNew()).as("there is no file yet").isNull();

        replace(Samples.modelFile(4, 0.25f, 100, 1));
        ModelWeights first = file.readIfNew();
        assertThat(first.number()).isEqualTo(100);
        assertThat(first.views()).isEqualTo(1_000_000);
        assertThat(file.readIfNew()).as("nothing has changed").isNull();

        replace(Samples.modelFile(4, 0.25f, 200, 2));
        assertThat(file.readIfNew().number()).isEqualTo(200);
        assertThat(first.number()).as("the old model still works").isEqualTo(100);
        assertThat(first.campaignWeights().byteSize()).isEqualTo(16 * 4);
    }

    @Test
    void ignoresAFileThatIsDamaged() throws IOException {
        byte[] damaged = Samples.modelFile(4, 0.25f, 100, 1);
        damaged[70] ^= 1;
        replace(damaged);
        assertThat(file.readIfNew()).isNull();
        replace(new byte[0]);
        assertThat(file.readIfNew()).isNull();

        replace(Samples.modelFile(4, 0.25f, 300, 1));
        assertThat(file.readIfNew().number()).isEqualTo(300);
    }

    /** As adtrain does it: a new file takes the place of the old one in one step. */
    private void replace(byte[] contents) throws IOException {
        Path aside = Files.write(folder.resolve("aside"), contents);
        Files.move(aside, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
