package dev.tkachuk.adnet.writer;

import dev.tkachuk.adnet.service.Environment;
import dev.tkachuk.adnet.service.Secret;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What the writer has to know before it can start.
 *
 * @param kafka host and port of one or more brokers
 * @param group writers with the same name share the work
 * @param batchEvents how many events make a batch; one insert should be one block for ClickHouse, which ends at a million
 * @param batchWait after which a smaller batch is written too
 */
record Settings(
        String address,
        int adminPort,
        String kafka,
        String group,
        URI clickHouse,
        String database,
        String user,
        Secret password,
        int batchEvents,
        Duration batchWait) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    /** Reads the variables that start with EVENTWRITER_. */
    static Settings from(Map<String, String> variables) {
        Environment environment = new Environment("EVENTWRITER_", variables);
        Settings settings = new Settings(
                environment.text("ADDRESS", "127.0.0.1"),
                environment.number("ADMIN_PORT", "8083", 0, 65_535),
                environment.text("KAFKA", null),
                environment.text("GROUP", "adnet.event-writer"),
                environment.webAddress("CLICKHOUSE"),
                environment.read("DATABASE", "adnet", Settings::name),
                environment.text("USER", "writer"),
                environment.secret("PASSWORD"),
                environment.number("BATCH_EVENTS", "100000", 1, 1_000_000),
                Duration.ofMillis(environment.number("BATCH_MILLIS", "1000", 1, 60_000)));
        environment.rejectOthers();
        return settings;
    }

    /** It becomes a part of a statement, where a parameter is not possible. */
    private static String name(String value) {
        if (!NAME.matcher(value).matches()) {
            throw new IllegalArgumentException("a name has small letters, digits and _, and begins with a letter");
        }
        return value;
    }
}
