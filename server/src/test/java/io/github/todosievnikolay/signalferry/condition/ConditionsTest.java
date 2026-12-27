package io.github.todosievnikolay.signalferry.condition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class ConditionsTest {

    /** The same setting as in application.yml. */
    private static final JsonMapper JSON =
            JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final JsonNode PAYLOAD = JSON.readTree("""
            {"country": "PL", "total": 120.50, "price": "49.90", "paid": true, "note": null, "empty": "", "zero": 0,
             "large": 12345678901234567890.5, "customer": {"first name": "Zoë", "tier": "gold"}, "tags": ["new", "red"],
             "items": [{"sku": "A-1", "count": 2}, {"sku": "B-7", "count": 10}, {"count": null}], "nothing": []}""");

    private static Condition condition(String field, Operator operator, String... values) {
        return new Condition(field, operator, List.of(values));
    }

    private static boolean sent(Condition... conditions) {
        return Conditions.of(List.of(conditions)).check(PAYLOAD).sent();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            data.country                | EQUALS       | PL            | true
            data.country                | EQUALS       | DE;PL         | true
            data.country                | EQUALS       | DE;FR         | false
            data.country                | EQUALS       | pl            | false
            data.total                  | EQUALS       | 120.5         | true
            data.total                  | EQUALS       | 120.51        | false
            data.zero                   | EQUALS       | 0.00          | true
            data.price                  | EQUALS       | 49.90         | true
            data.price                  | EQUALS       | 49.9          | false
            data.paid                   | EQUALS       | true          | true
            data.note                   | EQUALS       | null          | false
            data.customer               | EQUALS       | gold          | false
            data.customer.tier          | EQUALS       | gold          | true
            data.customer.'first name'  | EQUALS       | Zoë           | true
            data.tags                   | EQUALS       | red           | true
            data.tags.0                 | EQUALS       | red           | false
            data.items.*.sku            | EQUALS       | B-7           | true
            data.items.*.sku            | EQUALS       | C-1           | false
            data.unknown                | EQUALS       | PL            | false
            data.country                | NOT_EQUALS   | DE;FR         | true
            data.country                | NOT_EQUALS   | DE;PL         | false
            data.unknown                | NOT_EQUALS   | DE            | true
            data.note                   | NOT_EQUALS   | DE            | true
            data.items.*.sku            | NOT_EQUALS   | A-1           | false
            data.items.*.sku            | CONTAINS     | -7            | true
            data.customer.tier          | CONTAINS     | old;silver    | true
            data.customer.tier          | STARTS_WITH  | old           | false
            data.customer.tier          | STARTS_WITH  | go            | true
            data.total                  | GREATER_THAN | 100           | true
            data.total                  | GREATER_THAN | 120.50        | false
            data.total                  | AT_LEAST     | 120.50        | true
            data.total                  | LESS_THAN    | 120.50        | false
            data.total                  | AT_MOST      | 120.50        | true
            data.price                  | LESS_THAN    | 50            | true
            data.large                  | GREATER_THAN | 12345678901234567890.4 | true
            data.country                | LESS_THAN    | 50            | false
            data.unknown                | LESS_THAN    | 50            | false
            data.items.*.count          | AT_LEAST     | 10            | true
            data.items.*.count          | GREATER_THAN | 10            | false
            data.country                | EXISTS       |               | true
            data.empty                  | EXISTS       |               | true
            data.customer               | EXISTS       |               | true
            data.note                   | EXISTS       |               | false
            data.nothing                | EXISTS       |               | false
            data.unknown.deeper         | EXISTS       |               | false
            data.note                   | MISSING      |               | true
            data.country                | MISSING      |               | false
            data.items.*.name           | MISSING      |               | true
            """)
    void everyOperator(String field, Operator operator, String values, boolean sent) {
        assertThat(sent(condition(field, operator, values == null ? new String[0] : values.split(";")))).isEqualTo(sent);
    }

    @Test
    void allConditionsHaveToBeTrue() {
        Condition poland = condition("data.country", Operator.EQUALS, "PL");
        Condition large = condition("data.total", Operator.GREATER_THAN, "500");

        assertThat(sent()).isTrue();
        assertThat(sent(poland, condition("data.empty", Operator.EQUALS, ""))).isTrue();
        Conditions.Verdict verdict = Conditions.of(List.of(poland, large)).check(PAYLOAD);
        assertThat(verdict.sent()).isFalse();
        assertThat(verdict.broken()).isEqualTo(large);
        assertThat(verdict.actual()).isEqualTo("120.50");
        assertThat(large.describe()).isEqualTo("data.total is greater than 500");
        assertThat(condition("data.country", Operator.EQUALS, "PL", "", "DE").describe()).isEqualTo("data.country is PL or empty or DE");
        assertThat(condition("data.note", Operator.MISSING).describe()).isEqualTo("data.note is missing");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            data.unknown       | missing
            data.note          | missing
            data.nothing       | an empty list
            data.customer      | an object
            data.items         | an object, an object, an object
            data.tags          | new, red
            data.items.*.count | 2, 10
            """)
    void peopleSeeWhatTheEventHasInstead(String field, String actual) {
        assertThat(Conditions.of(List.of(condition(field, Operator.EQUALS, "x"))).check(PAYLOAD).actual()).isEqualTo(actual);
    }

    @Test
    void aLongValueIsCutForPeople() {
        JsonNode payload = JSON.createObjectNode().put("text", "a".repeat(500))
                .set("list", JSON.readTree("[" + "\"abcdefghi\",".repeat(50) + "\"z\"]"));
        assertThat(Conditions.of(List.of(condition("data.text", Operator.EQUALS, "x"))).check(payload).actual()).isEqualTo("a".repeat(60) + "…");
        assertThat(Conditions.of(List.of(condition("data.list", Operator.EQUALS, "x"))).check(payload).actual())
                .startsWith("abcdefghi, abc").endsWith("…").hasSizeLessThanOrEqualTo(61);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            country       | EQUALS       | PL   | the field "country" has to start with data. as in data.country
            type          | EQUALS       | PL   | the field "type" has to start with data. as in data.country
            data          | EXISTS       |      | the field "data" has to start with data. as in data.country
            data.         | EQUALS       | PL   | "data." is not understood: a name is missing
            data.a b      | EQUALS       | PL   | "data.a b" is not understood: write names with a dot between them, and quotation marks around a name such as 'first name'
            data.'a       | EQUALS       | PL   | "data.'a" is not understood: a quotation mark ' is missing at the end
            data.a        | EQUALS       |      | the condition for data.a needs a value
            data.a        | MISSING      | x    | the condition for data.a has a value, but MISSING needs none
            data.a        | AT_LEAST     | x    | "x" in the condition for data.a is not a number
            data.a        | LESS_THAN    | 1;2  | the condition for data.a can have only one number
            """)
    void aMistakeIsExplained(String field, Operator operator, String values, String message) {
        assertThatThrownBy(() -> sent(condition(field, operator, values == null ? new String[0] : values.split(";"))))
                .isInstanceOf(ConditionException.class).hasMessage(message);
    }

    @Test
    void thereAreLimits() {
        Condition condition = condition("data.a", Operator.EQUALS, "x");
        assertThat(Conditions.of(Collections.nCopies(20, condition)).toJson(JSON)).isNotNull();
        assertThatThrownBy(() -> Conditions.of(Collections.nCopies(21, condition))).hasMessage("an endpoint can have 20 conditions and no more");
        String[] many = new String[51];
        Arrays.setAll(many, i -> "" + i);
        assertThatThrownBy(() -> sent(condition("data.a", Operator.EQUALS, many))).hasMessage("the condition for data.a has more than 50 values");
        assertThatThrownBy(() -> sent(condition("data.a", Operator.CONTAINS, "x", ""))).hasMessage("the condition for data.a has an empty value");
        assertThatThrownBy(() -> sent(condition("data." + "a".repeat(200), Operator.EXISTS))).hasMessageContaining("longer than 200 characters");
        assertThatThrownBy(() -> Conditions.of(List.of(condition("data.a", Operator.EQUALS, "x".repeat(10_000)))).toJson(JSON))
                .hasMessage("the conditions together are longer than 10000 characters");
        assertThatThrownBy(() -> Conditions.of(List.of(condition("data.a", Operator.EQUALS, "\0"))).toJson(JSON))
                .hasMessageContaining("number 0");
    }

    @Test
    void theDatabaseKeepsThemAsTheyWere() {
        List<Condition> conditions = List.of(condition("data.a", Operator.EQUALS, "x", "ü\"\\u0000"), condition("data.b", Operator.EXISTS));

        assertThat(Conditions.fromJson(JSON, Conditions.of(conditions).toJson(JSON))).isEqualTo(conditions);
        assertThat(Conditions.of(List.of()).toJson(JSON)).isNull();
        assertThat(Conditions.fromJson(JSON, null)).isEmpty();
    }

    /** Whoever sends the event waits for this, and a strange condition of one customer must not lose an event. */
    @Test
    void anEventThatIsTooMuchWorkIsSent() {
        String longNumber = "8".repeat(95);
        String[] many = new String[50];
        Arrays.setAll(many, i -> "-" + (i + 1));
        String[] parts = new String[50];
        Arrays.setAll(parts, i -> "a".repeat(100) + i);
        ObjectNode payload = JSON.createObjectNode().put("text", "a".repeat(250_000));
        for (int length : new int[] {1_000, 100_000}) {
            ArrayNode numbers = payload.putArray("numbers" + length);
            ArrayNode texts = payload.putArray("texts" + length);
            for (int i = 0; i < length; i++) {
                numbers.add(i);
                texts.add(longNumber);
            }
        }

        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            assertThat(sent(payload, condition("data.numbers1000", Operator.EQUALS, many))).isFalse();
            assertThat(sent(payload, condition("data.numbers100000", Operator.EQUALS, many))).isTrue();
            // reading a long number takes longer than comparing a text
            assertThat(sent(payload, condition("data.texts1000", Operator.LESS_THAN, "1"))).isFalse();
            assertThat(sent(payload, condition("data.texts100000", Operator.EQUALS, "1"))).isFalse();
            assertThat(sent(payload, condition("data.texts100000", Operator.LESS_THAN, "1"))).isTrue();
            Conditions.of(Collections.nCopies(20, condition("data.text", Operator.CONTAINS, parts))).check(payload);
        });
    }

    private static boolean sent(JsonNode payload, Condition condition) {
        return Conditions.of(List.of(condition)).check(payload).sent();
    }

    @Test
    void aNumberWithAHugeExponentIsNoTrap() {
        JsonNode payload = JSON.createObjectNode().put("a", "1e999999999").put("b", "9".repeat(5000));
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            assertThat(Conditions.of(List.of(condition("data.a", Operator.GREATER_THAN, "1e-999999999"))).check(payload).sent()).isTrue();
            assertThat(Conditions.of(List.of(condition("data.b", Operator.GREATER_THAN, "1"))).check(payload).sent()).isFalse();
        });
    }
}
