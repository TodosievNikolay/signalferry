package io.github.todosievnikolay.signalferry.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Runs client-ts/test/live.ts: the TypeScript client against the real server, like {@link ClientIT} for Java. */
@ServerTest
class TypeScriptClientIT {

    /** Older ones cannot run TypeScript. */
    private static final Runtime.Version OLDEST_NODE = Runtime.Version.parse("22.18");

    @LocalServerPort
    private int port;

    @TempDir
    private Path directory;

    private record Result(int exitCode, String output) {
    }

    private Result node(String argument) throws IOException, InterruptedException {
        Path output = directory.resolve("node.log");
        ProcessBuilder builder = new ProcessBuilder(List.of("node", argument)).redirectErrorStream(true)
                .redirectOutput(output.toFile());
        builder.environment().putAll(Map.of("SIGNALFERRY_URL", "http://127.0.0.1:" + port,
                "SIGNALFERRY_ADMIN_TOKEN", Api.ADMIN_TOKEN));
        Process process = builder.start();
        boolean ended = process.waitFor(60, TimeUnit.SECONDS);
        if (!ended) {
            process.destroyForcibly().waitFor();
        }
        return new Result(ended ? process.exitValue() : -1, Files.readString(output));
    }

    private boolean nodeIsInstalled() throws InterruptedException {
        try {
            return Runtime.Version.parse(node("--version").output().strip().substring(1)).compareTo(OLDEST_NODE) >= 0;
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void speaksTheSameLanguageAsTheServer() throws Exception {
        assumeTrue(System.getenv("CI") != null || nodeIsInstalled(), "Node.js " + OLDEST_NODE + " or newer is not installed");

        Result result = node("../client-ts/test/live.ts");

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).as("the tests have run").containsPattern("pass [1-9]").contains("fail 0");
    }
}
