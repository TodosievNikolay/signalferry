package io.github.todosievnikolay.signalferry.api;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * What {@code /docs} shows comes from the Javadoc of the controllers. Every call that has none is a finding. That the
 * documented answers are the real ones is checked by all tests that use {@link Api}.
 */
@ServerTest
class DocumentationIT {

    @LocalServerPort
    int port;

    private String text;
    private JsonNode docs;

    private record Operation(String method, String path, JsonNode json) {

        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    @BeforeEach
    void read() {
        Api.Response response = expect(200, new Api(port, null).get("/v3/api-docs"));
        text = response.text();
        docs = response.json();
    }

    private List<Operation> operations() {
        List<Operation> operations = new ArrayList<>();
        docs.get("paths").properties().forEach(path -> path.getValue().properties().forEach(method ->
                operations.add(new Operation(method.getKey().toUpperCase(), path.getKey(), method.getValue()))));
        assertThat(operations).hasSizeGreaterThan(30);
        return operations;
    }

    @Test
    void everyCallHasAHeadingAndAnExplanation() {
        Set<String> tags = new HashSet<>();
        docs.get("tags").forEach(tag -> tags.add(tag.get("name").asString()));

        assertThat(operations()).allSatisfy(operation -> {
            // a heading is shown as it is, without Markdown
            String heading = text(operation.json(), "summary");
            assertThat(heading).isNotBlank().doesNotContain("`").doesNotEndWith(".").hasSizeLessThan(80);
            assertThat(text(operation.json(), "description")).isNotBlank().doesNotStartWith(heading);
            assertThat(tags).contains(operation.json().at("/tags/0").asString());
        });
    }

    @Test
    void everythingThatOneSendsIsExplained() {
        for (Operation operation : operations()) {
            for (JsonNode parameter : operation.json().path("parameters")) {
                assertThat(text(parameter, "description")).as("%s: %s", operation, parameter.get("name")).isNotBlank();
            }
            String body = operation.json().at("/requestBody/content/application~1json/schema/$ref").asString("");
            if (!body.isEmpty()) {
                docs.at(body.substring(1)).get("properties").properties().forEach(field ->
                        assertThat(text(field.getValue(), "description")).as("%s: %s", operation, field.getKey()).isNotBlank());
            }
        }
    }

    @Test
    void nothingOfTheJavadocIsLeftOver() {
        assertThat(text).doesNotContain("{@", "<code>", "<p>", "&quot;", "&lt;");
    }

    @Test
    void anErrorLooksLikeTheDocumentationSays() {
        Api api = Api.newTenant(port);
        Set<String> real = new TreeSet<>(expect(400, api.post("/v1/api-keys", "{}")).json().propertyNames());
        real.addAll(expect(404, api.get("/v1/consumers/nobody")).json().propertyNames());

        assertThat(docs.at("/components/schemas/Problem/properties").propertyNames()).containsExactlyInAnyOrderElementsOf(real);
        assertThat(operations()).allSatisfy(operation -> operation.json().get("responses").properties().stream()
                .filter(answer -> answer.getKey().startsWith("4")).forEach(entry -> {
                    String status = entry.getKey();
                    JsonNode answer = entry.getValue();
                    assertThat(answer.get("content").propertyNames()).containsExactly("application/problem+json");
                    assertThat(text(answer, "description")).isNotBlank();
                    assertThat(answer.at("/content/application~1problem+json/example/status").asInt())
                            .isEqualTo(Integer.parseInt(status));
                }));
    }

    @Test
    void theAnswersThatAreTheSameEverywhereAreDocumentedCorrectly() {
        Api api = Api.newTenant(port);
        Api operator = new Api(port, Api.ADMIN_TOKEN);
        Api anonymous = new Api(port, null);
        for (Operation operation : operations()) {
            String path = operation.path().replace("{consumer}", "shop-1").replace("{name}", "order.paid").replace("{id}", "x");
            expect(401, anonymous.send(operation.method(), path, "{}", Map.of()));
            if (operation.path().contains("{id}")) {
                expect(400, (path.startsWith("/admin") ? operator : api).send(operation.method(), path, "{}", Map.of()));
            }
        }
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).asString("");
    }
}
