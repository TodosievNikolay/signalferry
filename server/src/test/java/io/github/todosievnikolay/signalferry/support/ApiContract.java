package io.github.todosievnikolay.signalferry.support;

import static io.github.todosievnikolay.signalferry.support.Api.expect;

import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.JsonNode;

/**
 * Compares every answer that a test gets with the documentation of the API. A new kind of error that nobody has described
 * makes the test fail that provokes it.
 */
final class ApiContract {

    static final String PATH = "/v3/api-docs";

    /** Any server may answer like this, so it is not said again for every call. */
    private static final Set<Integer> COMMON = Set.of(405, 415, 500);

    private static @Nullable JsonNode paths;

    private ApiContract() {
    }

    static void check(int port, String method, String url, int status) {
        String path = url.split("\\?", 2)[0];
        if (!path.startsWith("/v1/") && !path.startsWith("/admin/") || COMMON.contains(status)) {
            return;
        }
        for (var documented : paths(port).properties()) {
            JsonNode operation = documented.getValue().get(method.toLowerCase());
            if (operation != null && matches(documented.getKey(), path) && !operation.get("responses").has("" + status)) {
                throw new AssertionError(method + " " + documented.getKey() + " has answered " + status
                        + ", but the documentation knows only " + operation.get("responses").propertyNames());
            }
        }
    }

    private static boolean matches(String template, String path) {
        return PathPatternParser.defaultInstance.parse(template).matches(PathContainer.parsePath(path));
    }

    private static synchronized JsonNode paths(int port) {
        if (paths == null) {
            paths = expect(200, new Api(port, null).get(PATH)).json().get("paths");
        }
        return paths;
    }
}
