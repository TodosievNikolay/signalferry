package io.github.todosievnikolay.signalferry.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class BodyTemplateTest {

    /** The same setting as in application.yml. */
    private static final JsonMapper JSON =
            JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final UUID ID = UUID.fromString("0198c5a0-0000-7000-8000-000000000001");
    private static final String EVENT = """
            {"type": "order.created", "timestamp": "2026-12-24T18:00:00Z", "data": {
              "id": 17, "total": 49.90, "large": 12345678901234567890.0123456789, "paid": true, "note": null, "empty": "",
              "customer": {"name": "Zoë \\"Z\\" O'Neil", "first name": "Zoë", "a.b": 1},
              "items": [{"name": "Boots", "tags": ["warm", "red"]}, {"name": "Hat", "tags": []}, {"price": 3}],
              "codes": [1, "b", null], "nothing": [], "0": "zero"}}""";

    private static BodyTemplate.Result apply(String template, String event) {
        return BodyTemplate.parse(JSON, template).apply(event, ID);
    }

    /** What one text of a template becomes. */
    private static String value(String text) {
        String body = apply(JSON.writeValueAsString(new String[] {text}), EVENT).body();
        return body.substring(1, body.length() - 1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            {{ data.id }}                    | 17
            {{data.id}}                      | 17
            {{ data.total }}                 | 49.90
            {{ data.large }}                 | 12345678901234567890.0123456789
            {{ data.paid }}                  | true
            {{ data.note }}                  | null
            {{ data.unknown.name }}          | null
            {{ data.id.name }}               | null
            {{ data.nothing }}               | []
            {{ data.items.0.name }}          | "Boots"
            {{ data.items.0 }}               | {"name":"Boots","tags":["warm","red"]}
            {{ data.items.9.name }}          | null
            {{ data.items.name }}            | null
            {{ data.0 }}                     | "zero"
            {{ data.items.*.name }}          | ["Boots","Hat"]
            {{ data.items.*.tags }}          | [["warm","red"],[]]
            {{ data.items.*.tags.* }}        | ["warm","red"]
            {{ data.items.*.color }}         | null
            {{ data.nothing.*.name }}        | []
            {{ data.customer.* }}            | null
            {{ data.customer.'first name' }} | "Zoë"
            {{ data.customer.'a.b' }}        | 1
            {{ data.note ?? 'none' }}        | "none"
            {{ data.empty ?? 'none' }}       | ""
            {{ data.x ?? data.y ?? data.id }}| 17
            {{ data.x ?? 'it''s ?? }}' }}    | "it's ?? }}"
            {{ type }}                       | "order.created"
            {{ timestamp }}                  | "2026-12-24T18:00:00Z"
            {{ id }}                         | "0198c5a0-0000-7000-8000-000000000001"
            {{ test }}                       | false
            """)
    void aPlaceholderAloneKeepsTheTypeOfTheValue(String text, String expected) {
        assertThat(value(text)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            Order {{ data.id }}: {{ data.total }} EUR | "Order 17: 49.90 EUR"
            {{ data.id }}{{ data.paid }}              | "17true"
            for {{ data.customer.name }}              | "for Zoë \\"Z\\" O'Neil"
            note: {{ data.note }}{{ data.unknown }}.  | "note: ."
            items: {{ data.items.*.name }}            | "items: Boots, Hat"
            codes: {{ data.codes }}                   | "codes: 1, b, "
            see {{ data.items.*.tags }}               | "see [[\\"warm\\",\\"red\\"],[]]"
            see {{ data.items.1 }}                    | "see {\\"name\\":\\"Hat\\",\\"tags\\":[]}"
            {{ '{{' }} data }}                        | "{{ data }}"
            { data.id } }} {                          | "{ data.id } }} {"
            """)
    void inATextTheValueIsWrittenForPeople(String text, String expected) {
        assertThat(value(text)).isEqualTo(expected);
    }

    @Test
    void everythingElseStaysAsItIs() {
        assertThat(apply("""
                {"text": "New order", "count": 1.50, "deep": {"list": [null, true, "{{ data.id }}"]}, "none": {}, "é": []}""",
                EVENT).body()).isEqualTo("""
                {"text":"New order","count":1.50,"deep":{"list":[null,true,17]},"none":{},"é":[]}""");
        assertThat(apply("\"{{ data.items.1 }}\"", EVENT).body()).isEqualTo("{\"name\":\"Hat\",\"tags\":[]}");
    }

    /** A value is never read as JSON or as a template, so a customer of a customer cannot add anything to the body. */
    @Test
    void aValueCannotChangeTheStructure() {
        String event = """
                {"type": "a", "data": {"name": "\\", \\"admin\\": true, \\"x\\": \\"{{ data.secret }}\\n", "secret": "s3cret"}}""";

        String body = apply("{\"text\": \"Hi {{ data.name }}\", \"alone\": \"{{ data.name }}\"}", event).body();

        assertThat(body).doesNotContain("s3cret");
        assertThat(JSON.readTree(body).propertyNames()).containsExactly("text", "alone");
        assertThat(JSON.readTree(body).get("text").asString()).isEqualTo("Hi \", \"admin\": true, \"x\": \"{{ data.secret }}\n");
    }

    @Test
    void whatTheEventDoesNotHaveIsReported() {
        assertThat(apply("""
                ["{{ data.nmae }}", "a {{ data.items.*.color }}", "{{ data.x ?? data.y }}", "{{ data.nmae }}",
                 "{{ data.z ?? 'fine' }}", "{{ data.note }}", "{{ data.id }}", "{{ test }}"]""", EVENT).missing())
                .containsExactly("data.nmae", "data.items.*.color", "data.x", "data.y");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            {{ data.id        | }} is missing at the end
            {{                | a name is missing
            {{ }}             | a name is missing
            {{ data..id }}    | a name is missing
            {{ data. }}       | a name is missing
            {{ data.id ?? }}  | a name is missing
            {{ data.id ? 1 }} | after a value comes ?? or }}
            {{ data id }}     | after a value comes ?? or }}
            {{ data.a*b }}    | after a value comes ?? or }}
            {{ 'a' 'b' }}     | after a value comes ?? or }}
            {{ data.id ?? 'x }} | a quotation mark ' is missing at the end
            {{ order.id }}    | a path starts with data, type, timestamp, id or test
            {{ *.id }}        | a path starts with data, type, timestamp, id or test
            """)
    void aMistakeIsExplained(String text, String reason) {
        assertThatThrownBy(() -> value("before " + text)).isInstanceOf(TemplateException.class)
                .hasMessage("\"" + text + "\" is not understood: " + reason);
    }

    @Test
    void filtersOfOtherLanguagesAreAMistake() {
        assertThatThrownBy(() -> value("{{ data.id | upper }} and more")).isInstanceOf(TemplateException.class)
                .hasMessage("\"{{ data.id | upper }}\" is not understood: after a value comes ?? or }}");
        assertThatThrownBy(() -> value("{{ " + "x".repeat(100))).hasMessageStartingWith("\"{{ " + "x".repeat(57) + "…\" is");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "{", "{} {}", "{\n\n'a': 1}", "{\"a\": \"line\nbreak\"}", "\0", "{\"a\": \"\0\"}"})
    void aTemplateIsJson(String template) {
        assertThatThrownBy(() -> BodyTemplate.parse(JSON, template)).isInstanceOf(TemplateException.class)
                .message().containsPattern("is empty|is not JSON; look at line [1-3]$");
    }

    @Test
    void aTemplateHasLimits() {
        assertThatThrownBy(() -> BodyTemplate.parse(JSON, "{\"{{ data.id }}\": 1}"))
                .hasMessage("placeholders work in values only, not in the name \"{{ data.id }}\"");
        assertThatThrownBy(() -> BodyTemplate.parse(JSON, "\"" + "x".repeat(BodyTemplate.MAX_LENGTH) + "\""))
                .hasMessage("the template is longer than 10000 characters");
        assertThatThrownBy(() -> BodyTemplate.parse(JSON, "[".repeat(1000) + "]".repeat(1000)))
                .hasMessage("the template has too many levels");
    }

    @Test
    void theLargestEventPassesThrough() {
        String event = "{\"type\":\"a\",\"timestamp\":\"t\",\"data\":[" + "1,".repeat(125_000) + "1]}";

        assertThat(apply("{\"data\":\"{{ data }}\"}", event).body()).hasSize(event.length() - "\"type\":\"a\",\"timestamp\":\"t\",".length());
    }

    @Test
    void theExampleInTheReadmeWorks() throws IOException {
        String section = Files.readString(Path.of("../README.md")).split("## A body of your own")[1];
        String template = section.split("```json")[1].split("```")[0];

        assertThat(apply(template, EVENT).body()).isEqualTo("""
                {"text":"Order 17: 49.90 EUR","items":["Boots","Hat"],"key":"%s"}""".formatted(ID));
    }

    /** Each of these would be a way to stop the server for everybody if it was not refused quickly. */
    @Test
    void aTemplateCannotMakeTheServerBusy() {
        String numbers = "[" + IntStream.range(0, 40_000).mapToObj(Integer::toString).collect(Collectors.joining(",")) + "]";
        String empty = "[" + "{},".repeat(80_000) + "{}]";
        String nested = "[".repeat(400) + "1,".repeat(100_000) + "1" + "]".repeat(400);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertRefused(many("{{ data }}"), numbers, "the template makes more than");
            assertRefused(many("a {{ data }}"), numbers, "the template makes more than");
            assertRefused(many("{{ data.* }}"), numbers, "the template makes more than");
            assertRefused("[\"" + "{{ data }}".repeat(900) + "\"]", "[" + "null,".repeat(50_000) + "null]", "the template makes more than");
            assertRefused(many("{{ data.*.x }}"), empty, "the lists in this event are too long for the template");
            assertRefused("[\"{{ data" + ".*".repeat(400) + " }}\"]", nested, "the lists in this event are too long for the template");
            assertRefused("[".repeat(300) + "\"{{ data }}\"" + "]".repeat(300), nested, "the template and this event have too many levels");
        });
    }

    private static String many(String text) {
        return IntStream.range(0, 500).mapToObj(i -> "\"" + text + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    private static void assertRefused(String template, String data, String message) {
        assertThatThrownBy(() -> apply(template, "{\"type\":\"a\",\"data\":" + data + "}"))
                .isInstanceOf(TemplateException.class).hasMessageStartingWith(message);
    }
}
