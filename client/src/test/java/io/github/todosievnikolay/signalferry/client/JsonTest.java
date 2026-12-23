package io.github.todosievnikolay.signalferry.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JsonTest {

    @Test
    void readsEveryKindOfValue() {
        Json.Fields fields = Json.Fields.of("""
                 { "text" : "a\\"\\\\\\/\\b\\f\\n\\r\\t\\u00e9\\ud83d\\ude00é😀" , "number":-12, "no": null,
                   "list":["x" , "y"],"empty":[ ],"objects":[{"n":1},{"n":2}],"object":{ },"yes":true,"big":1.5e+300}\t""");

        assertThat(fields.text("text")).isEqualTo("a\"\\/\b\f\n\r\té😀é😀");
        assertThat(fields.number("number")).isEqualTo(-12);
        assertThat(fields.text("no")).isNull();
        assertThat(fields.text("missing")).isNull();
        assertThat(fields.texts("list")).containsExactly("x", "y");
        assertThat(fields.texts("empty")).isEmpty();
        assertThat(fields.objects("objects")).extracting(object -> object.number("n")).containsExactly(1, 2);
        assertThat(fields.object("object").values()).isEmpty();
        assertThat(fields.values().get("yes")).isEqualTo(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "{", "[1", "[1,]", "[,1]", "{\"a\"}", "{\"a\":}", "{\"a\":1,}", "{a:1}", "{'a':1}",
            "\"open", "\"line\nbreak\"", "\"\\x\"", "\"\\u12\"", "\"\\u12g4\"", "\"\\u١٢٣٤\"", "01", "1.", ".5", "+1", "-", "1e", "NaN",
            "tru", "nul", "1 2", "{} {}", "{}}", "\uFEFF{}", "// {}", "\u00a0{}"})
    void refusesWhatIsNotJson(String text) {
        assertThatThrownBy(() -> Json.parse(text)).isInstanceOf(Json.SyntaxException.class);
    }

    @Test
    void manyLevelsDoNotOverflowTheStack() {
        assertThat(Json.parse("[".repeat(1000) + "]".repeat(1000))).isInstanceOf(List.class);
        assertThatThrownBy(() -> Json.parse("[".repeat(100_000))).hasMessage("more than 1000 levels");
    }

    @Test
    void givesAnyValueBackAsText() {
        String value = "{\"b\":[1.10,-2e5,\"\\\"\\\\\",true,false,null,[],{}],\"a\":{\"é\":\"\"}}";

        Json.Fields fields = Json.Fields.of("{\"value\": " + value.replace(",", " ,\n ") + ", \"text\": \"x\", \"no\": null}");

        assertThat(fields.json("value")).isEqualTo(value);
        assertThat(fields.json("text")).isEqualTo("\"x\"");
        assertThat(fields.json("no")).isNull();
        assertThat(fields.json("missing")).isNull();
    }

    @Test
    void whatIsWrittenCanBeRead() {
        String text = "quote \" backslash \\ line\n tab\t zero\0 é 😀 </script>";

        String json = Json.writer().with("text", text).with("number", 7).with("list", List.of(text, "")).raw("raw", "[1.10]")
                .toString();

        assertThat(Json.Fields.of(json).text("text")).isEqualTo(text);
        assertThat(Json.Fields.of(json).number("number")).isEqualTo(7);
        assertThat(Json.Fields.of(json).texts("list")).containsExactly(text, "");
        assertThat(json).endsWith("\"raw\":[1.10]}").contains("zero\\u0000");
    }
}
