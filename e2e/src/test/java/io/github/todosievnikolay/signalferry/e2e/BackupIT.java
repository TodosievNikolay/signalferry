package io.github.todosievnikolay.signalferry.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Loses the whole database and starts again from a backup on another PostgreSQL server.
 *
 * <p>Needs the programs of PostgreSQL 18 and a shell. Without them it is skipped, except on the build server.
 */
class BackupIT {

    private static final int SHOPS = 5;
    private static final int BEFORE = 200;
    private static final int AFTER = 100;
    /** Its receiver is down until the database has been restored. */
    private static final String DOWN = "shop-down";
    private static final int WAITING = 20;
    private static final String[] SETTINGS = {
            "--signalferry.http.total-timeout=2s", "--signalferry.dispatcher.lease=4s", "--signalferry.retry.jitter=0",
            "--signalferry.retry.delays=2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s,2s",
            "--signalferry.circuit.open-for=1s", "--signalferry.circuit.max-open-for=1s"};

    private static Optional<Path> programs;

    @TempDir
    private Path backups;

    @BeforeAll
    static void findPrograms() {
        String suffix = File.separatorChar == '\\' ? ".exe" : "";
        // a fixed place first: an older version in the path cannot read PostgreSQL 18
        programs = Stream.concat(Stream.of("/usr/lib/postgresql/18/bin", "C:/Program Files/PostgreSQL/18/bin"),
                        Arrays.stream(System.getenv("PATH").split(File.pathSeparator)))
                .map(Path::of).filter(path -> Files.isExecutable(path.resolve("pg_dump" + suffix))).findFirst();
        assumeTrue(programs.isPresent() || System.getenv("CI") != null, "pg_dump of PostgreSQL 18 is not installed");
    }

    private record Result(int exitCode, String output) {
    }

    private Result run(Cluster cluster, String script, String... arguments) throws IOException, InterruptedException {
        return run(cluster.databaseSettings(), script, arguments);
    }

    private Result run(Map<String, String> database, String script, String... arguments)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("sh", "../scripts/" + script));
        command.addAll(Arrays.asList(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        Map<String, String> settings = new HashMap<>(database);
        settings.put("BACKUP_DIR", backups.toString().replace('\\', '/'));
        settings.put("PATH", programs.orElseThrow() + File.pathSeparator + System.getenv("PATH"));
        settings.put("LC_ALL", "C");
        // on Windows the name is "Path", and a second one would be ignored
        builder.environment().keySet().removeIf("PATH"::equalsIgnoreCase);
        builder.environment().putAll(settings);
        Path log = Files.createTempFile(backups, "script", ".log");
        Process process = builder.redirectOutput(log.toFile()).start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(script + " ends").isTrue();
        return new Result(process.exitValue(), new String(Files.readAllBytes(log), StandardCharsets.UTF_8).strip());
    }

    private static String send(Cluster.Node node, String key, int number) throws InterruptedException {
        String shop = number < WAITING ? DOWN : "shop-" + number % SHOPS;
        return Cluster.send(List.of(node), key, shop, number, new AtomicInteger());
    }

    private static void await(Cluster cluster, String sql, long expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        while (cluster.count(sql) != expected) {
            assertThat(System.nanoTime()).as(sql + " is " + cluster.count(sql) + ", not " + expected).isLessThan(deadline);
            Thread.sleep(50);
        }
    }

    @Test
    void aLostDatabaseComesBackFromABackup() throws Exception {
        String key;
        String secretOfShopDown;
        List<String> ids = new ArrayList<>();
        String backup;
        long inBackup;
        try (CountingReceiver receiver = new CountingReceiver(Duration.ofMillis(5)); Cluster fresh = new Cluster()) {
            try (Cluster lost = new Cluster()) {
                Cluster.Node node = lost.startNode(SETTINGS);
                key = node.createTenant();
                for (int i = 0; i < SHOPS; i++) {
                    receiver.expect("shop-" + i, createEndpoint(node, key, receiver, "shop-" + i));
                }
                secretOfShopDown = createEndpoint(node, key, receiver, DOWN);
                addWhatMustNotComeBack(lost);

                for (int i = 0; i < BEFORE; i++) {
                    ids.add(send(node, key, i));
                }
                // the backup is made while more messages arrive
                Thread client = Thread.ofPlatform().start(() -> {
                    try {
                        for (int i = BEFORE; i < BEFORE + AFTER; i++) {
                            ids.add(send(node, key, i));
                            Thread.sleep(10);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
                Path old = Files.createFile(backups.resolve("signalferry-old.dump"));
                Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofDays(16))));
                Path recent = Files.createFile(backups.resolve("signalferry-recent.dump"));
                Files.setLastModifiedTime(recent, FileTime.from(Instant.now().minus(Duration.ofDays(13))));
                Result result = run(lost, "backup.sh");
                assertThat(result.exitCode()).as(result.output()).isZero();
                backup = result.output();
                assertThat(old).as("older than 14 days").doesNotExist();
                assertThat(recent).exists();

                // cron only notices a backup that failed if the script says so
                Map<String, String> wrong = new HashMap<>(lost.databaseSettings());
                wrong.put("PGDATABASE", "missing");
                Result noBackup = run(wrong, "backup.sh");
                assertThat(noBackup.exitCode()).as(noBackup.output()).isEqualTo(1);
                assertThat(noBackup.output()).contains("missing");
                try (Stream<Path> files = Files.list(backups)) {
                    assertThat(files.filter(file -> file.toString().contains(".dump"))).containsExactlyInAnyOrder(recent, Path.of(backup));
                }
                client.join();
                assertThat(ids).hasSize(BEFORE + AFTER);
                await(lost, "select count(*) from delivery where status = 'PENDING'", WAITING);
                node.kill();
            }

            // A damaged file changes nothing. Cut it in the middle: on Linux pg_dump ends a file with a second table of
            // contents that nobody needs, and in a small backup that is a third of it.
            Path damaged = backups.resolve("damaged.dump");
            byte[] bytes = Files.readAllBytes(Path.of(backup));
            Files.write(damaged, Arrays.copyOf(bytes, bytes.length / 2));
            Result failed = run(fresh, "restore.sh", damaged.toString());
            assertThat(failed.exitCode()).as(failed.output()).isEqualTo(1);
            assertThat(fresh.count("select count(*) from pg_database where datname like 'signalferry%'")).isEqualTo(1);

            Result restored = run(fresh, "restore.sh", backup);
            assertThat(restored.exitCode()).as(restored.output()).isZero();
            assertThat(restored.output()).contains("The newest message is from 20", " deliveries are waiting");
            inBackup = fresh.count("select count(*) from message");
            assertThat(inBackup).isGreaterThanOrEqualTo(BEFORE).isLessThan(BEFORE + AFTER);
            for (String table : List.of("mail", "member_link", "portal_access", "throttle", "dashboard_session", "dashboard_session_attributes",
                    "message_allowance")) {
                assertThat(fresh.count("select count(*) from " + table)).as(table).isZero();
            }
            assertThat(fresh.count("select count(*) from member")).isEqualTo(1);

            // the receiver works again too; it knows only the secret from before the loss
            receiver.expect(DOWN, secretOfShopDown);
            Cluster.Node node = fresh.startNode(SETTINGS);
            // the application sends everything again and does not have to know what is missing
            List<String> again = new ArrayList<>();
            for (int i = 0; i < BEFORE + AFTER; i++) {
                again.add(send(node, key, i));
            }
            await(fresh, "select count(*) from delivery where status = 'PENDING'", 0);

            assertThat(again.subList(0, BEFORE)).as("messages of the backup are recognised").isEqualTo(ids.subList(0, BEFORE));
            assertThat(fresh.count("select count(*) from message")).isEqualTo(BEFORE + AFTER);
            assertThat(fresh.count("select count(*) from delivery where status = 'SUCCEEDED'")).isEqualTo(BEFORE + AFTER);
            assertThat(receiver.arrivals().keySet()).containsAll(again).containsAll(ids);
            assertThat(receiver.invalid()).as("wrong signatures").isZero();
            System.out.printf("backup test: %d of %d messages were in the backup, %d deliveries were waiting, %d KB%n",
                    inBackup, BEFORE + AFTER, WAITING, bytes.length / 1024);

            // on a server that has data already
            Result refused = run(fresh, "restore.sh", backup);
            assertThat(refused.exitCode()).isEqualTo(1);
            assertThat(refused.output()).contains("Stop all SignalFerry servers first");
            node.kill();
            Result replaced = run(fresh, "restore.sh", backup);
            assertThat(replaced.exitCode()).as(replaced.output()).isZero();
            assertThat(fresh.count("select count(*) from message")).isEqualTo(inBackup);
            String before = fresh.query("select datname from pg_database where datname like 'signalferry_before_%'");
            assertThat(replaced.output()).contains(before);
        }
    }

    private static String createEndpoint(Cluster.Node node, String key, CountingReceiver receiver, String name)
            throws IOException, InterruptedException {
        node.json("PUT", "/v1/consumers/" + name, key, "{\"name\":\"shop\"}");
        return node.json("POST", "/v1/consumers/" + name + "/endpoints", key, "{\"url\":\"" + receiver.url(name) + "\"}")
                .get("secret").asString();
    }

    private static void addWhatMustNotComeBack(Cluster cluster) throws Exception {
        cluster.execute("""
                insert into member (id, tenant_id, email, role, password_hash)
                    select uuidv7(), id, 'a@example.com', 'OWNER', 'x' from tenant;
                insert into member_link (token_hash, member_id, purpose, emailed, expires_at)
                    select 'x', id, 'RESET_PASSWORD', true, now() + interval '1 day' from member;
                insert into mail (id, recipient, subject, body, expires_at)
                    select uuidv7(), 'a@example.com', 's', 'x', now() + interval '1 day';
                insert into throttle (key, tries, window_ends_at) values ('x', 1, now() + interval '1 day');
                insert into portal_access (token_hash, kind, consumer_id, expires_at)
                select 'x', 'SESSION', id, now() + interval '1 day' from consumer limit 1;
                insert into dashboard_session values ('p', 's', 0, 0, 0, 9000000000000, 'x');
                insert into dashboard_session_attributes values ('p', 'a', 'x')""");
    }
}
