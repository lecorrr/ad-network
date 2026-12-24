package dev.tkachuk.adnet.service;

import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.LogManager;

/** What every program does before its work and while it works. */
public final class Startup {

    private static final Logger LOG = System.getLogger(Startup.class.getName());

    private static final int WRONG_SETTINGS = 2;
    private static final Duration LOOK = Duration.ofSeconds(1);

    private Startup() {}

    /** Sets up the log, says which version runs, and reads the settings. Wrong settings end the program. */
    public static <S> S begin(Class<?> main, String program, Function<Map<String, String>, S> settings)
            throws IOException {
        try (InputStream logging = Startup.class.getResourceAsStream("/logging.properties")) {
            LogManager.getLogManager().readConfiguration(logging);
        }
        String version = main.getPackage().getImplementationVersion();
        LOG.log(Level.INFO, program + " " + (version == null ? "from classes" : version));
        try {
            return settings.apply(System.getenv());
        } catch (IllegalArgumentException e) {
            System.err.println(program + ": " + e.getMessage());
            System.exit(WRONG_SETTINGS);
            throw e;
        }
    }

    /**
     * Keeps the calling thread until one of the threads that the program needs has died, and then ends the program, so
     * that whatever has started it starts it again. The way out leads through the shutdown hooks, as always.
     */
    public static void watch(Supplier<List<String>> deaths) throws InterruptedException {
        while (deaths.get().isEmpty()) {
            Thread.sleep(LOOK);
        }
        LOG.log(Level.ERROR, "ending, because these threads have died: " + String.join(", ", deaths.get()));
        System.exit(1);
    }
}
