package io.github.todosievnikolay.signalferry.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Copies backups with the real scripts. Only the connection is replaced: a program called "ssh" runs the command on this
 * computer and can lose a part of the answer. The build server also does it with the real SSH.
 */
class FetchBackupsIT {

    private static final String WORKS = "exec sh \"$command\"";

    @TempDir
    private Path folder;
    private Path server;
    private Path copies;
    private Path ssh;

    @BeforeEach
    void createServer() throws IOException {
        server = Files.createDirectory(folder.resolve("server"));
        copies = folder.resolve("my copies");
        ssh = Files.createDirectory(folder.resolve("bin")).resolve("ssh");
        connection(WORKS);
    }

    /** @param script what happens instead of a connection; {@code $command} is what should run on the server */
    private void connection(String script) throws IOException {
        Files.writeString(ssh, "#!/bin/sh\nfor command; do :; done\n" + script + "\n");
        assertThat(ssh.toFile().setExecutable(true)).isTrue();
    }

    private record Result(int exitCode, String output) {
    }

    private Result fetch() throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("sh", "../scripts/fetch-backups.sh", "root@server", copies.toString())
                .redirectErrorStream(true);
        Map<String, String> settings = new HashMap<>(Map.of("BACKUP_DIR", slashes(server), "BACKUP_NOTIFY", "no",
                "BACKUP_COMMAND", "../scripts/send-backups.sh", "LC_ALL", "C"));
        settings.put("PATH", ssh.getParent() + File.pathSeparator + System.getenv("PATH"));
        // on Windows the name is "Path", and a second one would be ignored
        builder.environment().keySet().removeIf("PATH"::equalsIgnoreCase);
        builder.environment().putAll(settings);
        Path log = Files.createTempFile(folder, "fetch", ".log");
        Process process = builder.redirectOutput(log.toFile()).start();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the script ends").isTrue();
        assertThat(files(copies)).as("nothing unfinished stays").noneMatch(name -> name.startsWith(".incoming"));
        return new Result(process.exitValue(), new String(Files.readAllBytes(log), StandardCharsets.UTF_8).strip());
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static List<String> files(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private static String backup(Path folder, int daysAgo) throws IOException {
        Instant time = Instant.now().minus(Duration.ofDays(daysAgo));
        String name = "signalferry-" + time.toString().substring(0, 10) + "T03-00-00Z.dump";
        byte[] content = new byte[50_000];
        new Random(daysAgo).nextBytes(content);
        Files.write(folder.resolve(name), content);
        Files.setLastModifiedTime(folder.resolve(name), FileTime.from(time));
        return name;
    }

    @Test
    void onlyNewBackupsAreFetched() throws Exception {
        String yesterday = backup(server, 1);
        Files.writeString(server.resolve("signalferry-unfinished.dump.part"), "x");
        Files.writeString(server.resolve("something-else.txt"), "x");

        Result first = fetch();
        assertThat(first.exitCode()).as(first.output()).isZero();
        assertThat(first.output()).isEqualTo("1 new, 1 here, the newest is " + yesterday);
        assertThat(files(copies)).containsExactly(yesterday);
        assertThat(copies.resolve(yesterday)).hasSameBinaryContentAs(server.resolve(yesterday));
        // the age counts, not the time of the copy
        assertThat(Files.getLastModifiedTime(copies.resolve(yesterday)).toInstant())
                .isBetween(Instant.now().minus(Duration.ofHours(25)), Instant.now().minus(Duration.ofHours(23)));

        String today = backup(server, 0);
        assertThat(fetch().output()).isEqualTo("1 new, 2 here, the newest is " + today);
        assertThat(fetch().output()).isEqualTo("0 new, 2 here, the newest is " + today);
    }

    /** Somebody has broken into the server, or a mistake has destroyed everything there. */
    @Test
    void theServerCannotChangeOrDeleteCopies() throws Exception {
        String backup = backup(server, 1);
        fetch();
        byte[] before = Files.readAllBytes(copies.resolve(backup));

        Files.writeString(server.resolve(backup), "encrypted, please pay");
        assertThat(fetch().exitCode()).isZero();
        assertThat(copies.resolve(backup)).hasBinaryContent(before);
        // even if it ignores what is here already
        connection("exec sh \"$command\" < /dev/null");
        assertThat(fetch().exitCode()).isZero();
        assertThat(copies.resolve(backup)).hasBinaryContent(before);

        Files.delete(server.resolve(backup));
        connection(WORKS);
        assertThat(fetch().exitCode()).isZero();
        assertThat(copies.resolve(backup)).hasBinaryContent(before);
    }

    @Test
    void aBrokenConnectionLeavesNoHalfBackup() throws Exception {
        String old = backup(server, 1);
        fetch();
        String backup = backup(server, 0);

        for (String broken : List.of("exit 255", "sh \"$command\" | head -c 20000", "sh \"$command\" | head -c 51000", "echo Welcome")) {
            connection(broken);
            Result result = fetch();
            assertThat(result.exitCode()).as(broken).isEqualTo(1);
            assertThat(result.output()).as(broken)
                    .contains("The backups of root@server did not arrive. The newest copy here is " + old + ".");
            assertThat(files(copies)).as(broken).containsExactly(old);
        }

        connection(WORKS);
        assertThat(fetch().output()).startsWith("1 new, 2 here");
        assertThat(copies.resolve(backup)).hasSameBinaryContentAs(server.resolve(backup));
    }

    @Test
    void aDamagedOrStrangeFileIsRefused() throws Exception {
        String backup = backup(server, 0);
        String archive = "cd \"$(mktemp -d)\" && cat > /dev/null && ";

        connection(archive + "echo wrong > " + backup + " && echo \"$(echo right | sha256sum | cut -d ' ' -f 1)  " + backup
                + "\" > SHA256SUMS && tar -cf - " + backup + " SHA256SUMS");
        Result damaged = fetch();
        assertThat(damaged.exitCode()).isEqualTo(1);
        assertThat(damaged.output()).contains(backup + " is damaged");

        for (String name : List.of("../evil.dump", "signalferry-/../../evil.dump", "evil.sh", "signalferry-a b.dump", "signalferry-..dump")) {
            connection(archive + "echo x > content && echo \"$(sha256sum < content | cut -d ' ' -f 1)  " + name
                    + "\" > SHA256SUMS && tar -cf - content SHA256SUMS");
            Result strange = fetch();
            assertThat(strange.exitCode()).as(name).isEqualTo(1);
            assertThat(strange.output()).as(name).contains("a strange name");
        }
        assertThat(files(copies)).isEmpty();
        assertThat(files(folder)).doesNotContain("evil.dump");
    }

    @Test
    void somebodyNoticesWhenTheServerMakesNoBackups() throws Exception {
        assertThat(fetch().output()).isEqualTo("root@server has made no backup for 3 days. The newest one is missing.");

        String last = backup(server, 4);
        Result result = fetch();
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).isEqualTo("root@server has made no backup for 3 days. The newest one is " + last + ".");
        assertThat(files(copies)).containsExactly(last);
    }

    @Test
    void oldCopiesAreDeletedOnlyWhileNewOnesArrive() throws Exception {
        Files.createDirectory(copies);
        String old = backup(copies, 31);
        String recent = backup(copies, 29);
        Files.writeString(copies.resolve("notes.txt"), "mine");
        Files.setLastModifiedTime(copies.resolve("notes.txt"), FileTime.from(Instant.now().minus(Duration.ofDays(90))));

        assertThat(fetch().exitCode()).isEqualTo(1);
        assertThat(files(copies)).contains(old, recent);

        String today = backup(server, 0);
        assertThat(fetch().output()).isEqualTo("1 new, 2 here, the newest is " + today);
        assertThat(files(copies)).containsExactlyInAnyOrder(recent, today, "notes.txt");
    }
}
