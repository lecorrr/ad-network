package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.engine.ModelWeights;
import java.io.EOFException;
import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import org.jspecify.annotations.Nullable;

/** The file with the click model. {@code adtrain} puts a new one in its place while the server runs. */
final class ModelFile {

    private static final Logger LOG = System.getLogger(ModelFile.class.getName());

    /** Tells one file from the next one at the same path. */
    private record Stamp(
            FileTime modified, long bytes, @Nullable Object fileKey) {}

    private final Path path;
    private @Nullable Stamp lastSeen;

    ModelFile(Path path) {
        this.path = path;
    }

    /**
     * The weights, if there is a file that was not there at the last call. One that is damaged is reported once and
     * otherwise ignored: the model in use is older, but it works.
     */
    @Nullable ModelWeights readIfNew() {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            Stamp stamp = new Stamp(attributes.lastModifiedTime(), attributes.size(), attributes.fileKey());
            if (stamp.equals(lastSeen)) {
                return null;
            }
            lastSeen = stamp;
            return ModelWeights.read(contents());
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException | IllegalArgumentException e) {
            LOG.log(Level.ERROR, "the click model in " + path + " cannot be used: " + e);
            return null;
        }
    }

    /** Read and not mapped: if somebody shortened a mapped file, the next look at its end would end the whole server. */
    private MemorySegment contents() throws IOException {
        try (FileChannel channel = FileChannel.open(path)) {
            MemorySegment memory = Arena.ofAuto().allocate(channel.size(), 64);
            ByteBuffer buffer = memory.asByteBuffer();
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) {
                    throw new EOFException("the file became shorter while it was read");
                }
            }
            return memory;
        }
    }
}
