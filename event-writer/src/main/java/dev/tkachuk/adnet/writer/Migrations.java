package dev.tkachuk.adnet.writer;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Brings the tables to the state that this version needs. Every file is applied once, in this order, and is never changed
 * afterwards: a change is a new file.
 *
 * <p>ClickHouse has no transactions for this. If a file fails in the middle, its first statements have happened and are
 * repeated next time, so all of them have to allow that (IF NOT EXISTS).
 */
final class Migrations {

    static final List<String> FILES = List.of("V1__events.sql", "V2__campaign_days.sql");

    private static final Logger LOG = System.getLogger(Migrations.class.getName());

    private static final Pattern COMMENT = Pattern.compile("(?m)^\\s*--.*$");
    private static final Pattern END_OF_STATEMENT = Pattern.compile(";\\s*(\\n|$)");

    private final ClickHouse clickHouse;

    Migrations(ClickHouse clickHouse) {
        this.clickHouse = clickHouse;
    }

    /** Applies what is missing, and returns how many files that were. */
    int apply() throws IOException, InterruptedException {
        clickHouse.createDatabase();
        clickHouse.execute("CREATE TABLE IF NOT EXISTS schema_versions"
                + " (file String, checksum String, applied_at DateTime('UTC') DEFAULT now())"
                + " ENGINE = MergeTree ORDER BY file");
        Map<String, String> applied = applied();
        int count = 0;
        for (String file : FILES) {
            String content = read(file);
            String checksum = checksum(content);
            String known = applied.get(file);
            if (known == null) {
                for (String statement : statements(content)) {
                    clickHouse.execute(statement);
                }
                clickHouse.execute(
                        "INSERT INTO schema_versions (file, checksum) VALUES ('" + file + "', '" + checksum + "')");
                LOG.log(Level.INFO, "applied " + file);
                count++;
            } else if (!known.equals(checksum)) {
                throw new IllegalStateException(
                        file + " was changed after it had been applied. A change has to be a new file");
            }
        }
        return count;
    }

    private Map<String, String> applied() throws IOException, InterruptedException {
        Map<String, String> applied = new HashMap<>();
        clickHouse.execute("SELECT file, checksum FROM schema_versions").lines().forEach(line -> {
            int tab = line.indexOf('\t');
            applied.put(line.substring(0, tab), line.substring(tab + 1));
        });
        return applied;
    }

    static List<String> statements(String content) {
        return END_OF_STATEMENT
                .splitAsStream(COMMENT.matcher(content).replaceAll(""))
                .map(String::strip)
                .filter(statement -> !statement.isEmpty())
                .toList();
    }

    static String read(String file) throws IOException {
        try (InputStream content = Migrations.class.getResourceAsStream("/clickhouse/" + file)) {
            if (content == null) {
                throw new IllegalStateException("there is no " + file + " in this program");
            }
            return new String(content.readAllBytes(), UTF_8);
        }
    }

    private static String checksum(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }
}
