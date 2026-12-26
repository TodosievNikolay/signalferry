package io.github.todosievnikolay.signalferry.e2e;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A PostgreSQL server and any number of SignalFerry processes that share it. */
public final class Cluster implements AutoCloseable {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final HttpClient HTTP = HttpClient.newHttpClient();

    private static final String ADMIN_TOKEN = "e2e-admin-token-0123456789";
    private static final String DATABASE = "signalferry";
    private static final Duration START_TIMEOUT = Duration.ofSeconds(60);
    private static final Pattern STARTED = Pattern.compile("Tomcat started on port (\\d+)");

    private final EmbeddedPostgres postgres;
    private final List<Node> nodes = new CopyOnWriteArrayList<>();

    public Cluster() throws IOException {
        postgres = EmbeddedPostgres.builder()
                .setLocaleConfig("locale", "C").setLocaleConfig("encoding", "UTF8")
                // off by default in this test database; without them the numbers of the benchmark would be a lie
                .setServerConfig("fsync", "on").setServerConfig("synchronous_commit", "on")
                .start();
        try (Connection connection = postgres.getPostgresDatabase().getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("create database " + DATABASE);
        } catch (SQLException e) {
            throw new IOException(e);
        }
    }

    /** How programs of PostgreSQL find the database. */
    public Map<String, String> databaseSettings() {
        return Map.of("PGHOST", "localhost", "PGPORT", Integer.toString(postgres.getPort()), "PGUSER", "postgres",
                "PGPASSWORD", "postgres", "PGDATABASE", DATABASE);
    }

    public record Node(int port, Process process) {

        public String url() {
            return "http://localhost:" + port;
        }

        /** Like {@code kill -9}: no shutdown hooks, no chance to finish anything. */
        public void kill() throws InterruptedException {
            process.destroyForcibly().waitFor();
        }

        /** Asks the node to finish its work and end. Windows has no such signal: there it is the same as a kill. */
        public void stop() throws InterruptedException {
            process.destroy();
            process.waitFor();
        }

        public HttpResponse<String> call(String method, String path, String token, String body, String... headers)
                throws IOException, InterruptedException {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url() + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
            for (int i = 0; i < headers.length; i += 2) {
                request.header(headers[i], headers[i + 1]);
            }
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        public JsonNode json(String method, String path, String token, String body)
                throws IOException, InterruptedException {
            HttpResponse<String> response = call(method, path, token, body);
            if (response.statusCode() >= 300) {
                throw new IllegalStateException(method + " " + path + ": " + response.statusCode() + " " + response.body());
            }
            return JSON.readTree(response.body());
        }

        /** How many values in the database still need another master key than the one of this node. */
        public long valuesWithOtherMasterKeys() throws IOException, InterruptedException {
            return json("GET", "/admin/master-keys", ADMIN_TOKEN, "").get("waiting").asLong();
        }

        public String createTenant() throws IOException, InterruptedException {
            return json("POST", "/admin/tenants", ADMIN_TOKEN, "{\"name\":\"e2e\"}").get("apiKey").asString();
        }
    }

    public Node startNode(String... settings) throws IOException, InterruptedException {
        Path log = Files.createTempFile(Files.createDirectories(Path.of("target")), "node-", ".log");
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx512m",
                // a port that is free now can be taken when the server is ready to use it, so it looks for one itself
                "-jar", serverJar().toString(), "--server.port=0"));
        command.addAll(Arrays.asList(settings));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().putAll(Map.of(
                "DB_URL", postgres.getJdbcUrl("postgres", DATABASE), "DB_USER", "postgres", "DB_PASSWORD", "postgres",
                "SIGNALFERRY_ADMIN_TOKEN", ADMIN_TOKEN,
                "SIGNALFERRY_MASTER_KEY", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
                "SIGNALFERRY_ALLOW_HTTP", "true", "SIGNALFERRY_ALLOW_PRIVATE_NETWORKS", "true"));
        Process process = builder.start();
        try {
            Node node = new Node(awaitPort(process, log), process);
            nodes.add(node);
            return node;
        } catch (IOException | InterruptedException | RuntimeException e) {
            process.destroyForcibly();
            throw e;
        }
    }

    /** The server writes this line when it is ready: the migrations are done and it accepts requests. */
    private static int awaitPort(Process process, Path log) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + START_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline && process.isAlive()) {
            Matcher started = STARTED.matcher(Files.readString(log));
            if (started.find()) {
                return Integer.parseInt(started.group(1));
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("the server did not start:\n" + Files.readString(log));
    }

    private static Path serverJar() throws IOException {
        for (Path target : List.of(Path.of("../server/target"), Path.of("server/target"))) {
            if (Files.isDirectory(target)) {
                try (Stream<Path> files = Files.list(target)) {
                    Optional<Path> jar = files.filter(file -> file.toString().endsWith("-exec.jar")).findFirst();
                    if (jar.isPresent()) {
                        return jar.get().toAbsolutePath().normalize();
                    }
                }
            }
        }
        throw new IllegalStateException("build the server first: ./mvnw install -DskipTests");
    }

    /**
     * Sends a message like a careful client. If a node dies during the call, the client cannot know whether the message
     * was stored. It asks the next node with the same idempotency key, which is safe in both cases.
     *
     * @return the id of the message
     */
    public static String send(List<Node> nodes, String key, String consumer, int number, AtomicInteger failovers)
            throws InterruptedException {
        for (Node node : nodes) {
            try {
                HttpResponse<String> response = node.call("POST", "/v1/consumers/" + consumer + "/messages", key,
                        "{\"eventType\":\"order.created\",\"payload\":{\"n\":" + number + "}}",
                        "Idempotency-Key", "order-" + number);
                if (response.statusCode() == 202) {
                    return JSON.readTree(response.body()).get("id").asString();
                }
            } catch (IOException e) {
                failovers.incrementAndGet();
            }
        }
        throw new IllegalStateException("no node accepted message " + number);
    }

    /** Runs a query that returns one value. */
    public String query(String sql) throws SQLException {
        try (Connection connection = postgres.getDatabase("postgres", DATABASE).getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    public void execute(String sql) throws SQLException {
        try (Connection connection = postgres.getDatabase("postgres", DATABASE).getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    public long count(String sql) throws SQLException {
        return Long.parseLong(query(sql));
    }

    @Override
    public void close() throws IOException {
        nodes.forEach(node -> node.process().destroyForcibly());
        for (Node node : nodes) {
            node.process().onExit().join();
        }
        postgres.close();
    }
}
