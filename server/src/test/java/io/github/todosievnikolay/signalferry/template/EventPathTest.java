package io.github.todosievnikolay.signalferry.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EventPathTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static Set<String> collect(String payload, int limit) {
        Set<String> paths = new LinkedHashSet<>();
        EventPath.collect(JSON.readTree(payload), "data", paths, limit);
        return paths;
    }

    @Test
    void everySuggestedPathLeadsToAValue() {
        String payload = """
                {"id": 1, "note": null, "tags": ["a"], "none": [], "customer": {"first name": "Zoë", "o'clock": 1, "a.b": 2, "": 3},
                 "items": [{"sku": "A"}, {"size": {"w": 1}}], "grid": [[1, 2], [3]]}""";

        Set<String> paths = collect(payload, 100);

        assertThat(paths).containsExactly("data.id", "data.note", "data.tags", "data.none", "data.customer.'first name'",
                "data.customer.'o''clock'", "data.customer.'a.b'", "data.customer.''", "data.items.*.sku", "data.items.*.size.w", "data.grid.*");
        JsonNode event = JSON.createObjectNode().set("data", JSON.readTree(payload));
        assertThat(paths).allSatisfy(path -> assertThat(EventPath.parse(path).find(event, amount -> { })).isNotNull());
    }

    @Test
    void aLargeEventDoesNotMakeALargeList() {
        assertThat(collect("{\"a\":" + "[{\"b\":".repeat(60) + "1" + "}]".repeat(60) + ",\"c\":1,\"d\":2,\"e\":3}", 2)).containsExactly("data.c", "data.d");
        assertThat(collect("17", 10)).containsExactly("data");
    }
}
