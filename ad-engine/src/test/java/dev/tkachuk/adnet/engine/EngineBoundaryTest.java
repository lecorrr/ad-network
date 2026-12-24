package dev.tkachuk.adnet.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** ARCHITECTURE.md says that the engine has no files, no network and no clock. This reads its class files and checks. */
class EngineBoundaryTest {

    private static final List<String> NOT_ALLOWED = List.of(
            "java/io/File",
            "java/net/",
            "java/nio/channels/",
            "java/nio/file/",
            "java/time/",
            "java/util/Date",
            "java/util/Random",
            "java/lang/Thread.",
            "java/lang/System.currentTimeMillis",
            "java/lang/System.nanoTime",
            "java/lang/System.getenv",
            "java/lang/System.getProperty");

    @Test
    void touchesNothingOutside() throws IOException, URISyntaxException {
        Path classes = Path.of(Auction.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        Set<String> used = new TreeSet<>();
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                collect(file, used);
            }
        }

        assertThat(used).as("the test sees what the classes use").contains("java/lang/Math.exp");
        assertThat(used).noneMatch(name -> NOT_ALLOWED.stream().anyMatch(name::startsWith));
    }

    private static void collect(Path file, Set<String> used) throws IOException {
        for (PoolEntry entry : ClassFile.of().parse(file).constantPool()) {
            if (entry instanceof ClassEntry type) {
                used.add(type.asInternalName());
            } else if (entry instanceof MemberRefEntry member) {
                used.add(member.owner().asInternalName() + "." + member.name().stringValue());
            }
        }
    }
}
