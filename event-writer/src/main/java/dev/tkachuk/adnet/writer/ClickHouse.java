package dev.tkachuk.adnet.writer;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.tkachuk.adnet.service.Secret;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Version;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** The part of ClickHouse's HTTP interface that this program needs. */
final class ClickHouse implements EventTable, AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(60);
    private static final int LONGEST_COMPLAINT = 500;

    /** Without the second one a repeated batch would be dropped from the table and counted twice in the reports. */
    private static final Map<String, String> ONCE = Map.of(
            "insert_deduplicate", "1",
            "deduplicate_blocks_in_dependent_materialized_views", "1",
            "async_insert", "0");

    private final URI server;
    private final String database;
    private final String user;
    private final Secret password;
    private final HttpClient http = HttpClient.newBuilder()
            .version(Version.HTTP_1_1)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();

    ClickHouse(URI server, String database, String user, Secret password) {
        this.server = server;
        this.database = database;
        this.user = user;
        this.password = password;
    }

    @Override
    public void insert(String token, EventRows rows) throws IOException, InterruptedException {
        Map<String, String> parameters = new HashMap<>(ONCE);
        parameters.put("database", database);
        parameters.put("insert_deduplication_token", token);
        parameters.put("query", "INSERT INTO events (" + EventRows.COLUMNS + ") FORMAT RowBinary");
        send(parameters, BodyPublishers.ofByteArray(rows.array(), 0, rows.length()));
    }

    /** Runs one statement and returns what it says, as text with tabs. */
    String execute(String statement) throws IOException, InterruptedException {
        return send(Map.of("database", database), BodyPublishers.ofString(statement));
    }

    /** Makes the database if there is none. Any other statement needs it. */
    void createDatabase() throws IOException, InterruptedException {
        send(Map.of(), BodyPublishers.ofString("CREATE DATABASE IF NOT EXISTS " + database));
    }

    private String send(Map<String, String> parameters, BodyPublisher body) throws IOException, InterruptedException {
        String query = parameters.entrySet().stream()
                .map(parameter -> parameter.getKey() + '=' + URLEncoder.encode(parameter.getValue(), UTF_8))
                .collect(Collectors.joining("&", "/?", ""));
        HttpRequest request = HttpRequest.newBuilder(server.resolve(query))
                .timeout(ANSWER_TIMEOUT)
                .header("X-ClickHouse-User", user)
                .header("X-ClickHouse-Key", password.value())
                .POST(body)
                .build();
        HttpResponse<String> answer = http.send(request, BodyHandlers.ofString());
        // An error that comes late can follow a status of 200. The header says so in every case.
        if (answer.statusCode() != 200
                || answer.headers().firstValue("X-ClickHouse-Exception-Code").isPresent()) {
            String complaint = answer.body().strip();
            throw new IOException("ClickHouse answered " + answer.statusCode() + ": "
                    + complaint.substring(0, Math.min(complaint.length(), LONGEST_COMPLAINT)));
        }
        return answer.body();
    }

    @Override
    public void close() {
        http.close();
    }
}
