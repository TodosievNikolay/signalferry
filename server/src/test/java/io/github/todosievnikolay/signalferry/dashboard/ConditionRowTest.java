package io.github.todosievnikolay.signalferry.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.condition.Condition;
import io.github.todosievnikolay.signalferry.condition.Operator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.util.LinkedMultiValueMap;

class ConditionRowTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            PL                      | PL
            PL, DE,FR               | PL;DE;FR
            New York , PL,, PL,     | New York;PL
            "Nowak, Anna", PL       | Nowak, Anna;PL
            "5"" pipe"              | 5" pipe
            5" pipe                 | 5" pipe
            "open, end              | open, end
            " a "                   | ` a `
            """)
    void severalValuesInOneField(String typed, String values) {
        assertThat(new ConditionRow("data.a", Operator.EQUALS, typed).condition().values()).containsExactly(values.split(";"));
    }

    @Test
    void anEmptyTextIsAValueToo() {
        assertThat(new ConditionRow("data.a", Operator.EQUALS, "\"\"").condition().values()).containsExactly("");
        assertThat(new ConditionRow("data.a", Operator.EQUALS, " , ").condition().values()).isEmpty();
    }

    @Test
    void whatWasSavedCanBeEditedWithoutAChange() {
        Condition condition = new Condition("data.a", Operator.NOT_EQUALS, List.of("PL", "Nowak, Anna", "5\" pipe", "\"", "", " a ", "x y"));
        assertThat(ConditionRow.of(condition).condition()).isEqualTo(condition);
    }

    @Test
    void theFormIsReadLineByLine() {
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        assertThat(ConditionRow.read(form)).isEmpty();
        form.addAll("field", List.of(" data.a ", "", "data.c"));
        form.addAll("operator", List.of("EXISTS", "EQUALS", "nonsense"));
        form.addAll("values", List.of("hidden", " ", "1, 2"));

        List<ConditionRow> rows = ConditionRow.read(form);

        assertThat(rows).containsExactly(new ConditionRow("data.a", Operator.EXISTS, "hidden"), ConditionRow.EMPTY,
                new ConditionRow("data.c", Operator.EQUALS, "1, 2"));
        assertThat(rows.get(1).isEmpty()).isTrue();
        assertThat(rows.getFirst().condition()).as("nobody sees this value").isEqualTo(new Condition("data.a", Operator.EXISTS, null));
    }
}
