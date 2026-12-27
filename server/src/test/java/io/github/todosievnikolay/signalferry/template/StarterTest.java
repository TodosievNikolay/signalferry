package io.github.todosievnikolay.signalferry.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StarterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String EVENT = """
            {"type":"order.paid","timestamp":"2026-12-24T18:00:00Z","data":{"id":17,"note":null,"items":[{"name":"Hat"}],
             "customer":{"name":"<!channel> @everyone","address":{"city":"Gdańsk"}},"{{ data }}":1,"first name":"Zoë"}}""";

    private static JsonNode apply(Starter starter, String event) {
        String template = starter.template(JSON, event);
        return JSON.readTree(BodyTemplate.parse(JSON, template).apply(event, new UUID(1, 2)).body());
    }

    @Test
    void theTextShowsTheSimpleValuesOfTheEvent() {
        String text = "order.paid\nid: 17\nnote: \ncustomer.name: <!channel> @everyone";

        JsonNode discord = apply(Starter.DISCORD, EVENT);
        assertThat(discord.get("content").asString()).isEqualTo(text);
        assertThat(discord.at("/allowed_mentions/parse")).as("nobody is called by a value").isEmpty();

        JsonNode slack = apply(Starter.SLACK, EVENT);
        assertThat(slack.get("text").asString()).isEqualTo("order.paid");
        assertThat(slack.at("/blocks/0/text/type").asString()).isEqualTo("plain_text");
        assertThat(slack.at("/blocks/0/text/text").asString()).isEqualTo(text);

        assertThat(apply(Starter.USUAL, EVENT)).isEqualTo(JSON.readTree(EVENT));
    }

    @ParameterizedTest
    @EnumSource
    void everyEventIsEnoughToStart(Starter starter) {
        for (String data : new String[] {"{}", "[1,{\"a\":2}]", "\"text\"", "null", "{\"list\":[]}"}) {
            String event = "{\"type\":\"a\",\"timestamp\":\"t\",\"data\":" + data + "}";
            assertThat(apply(starter, event).toString()).contains("a");
        }
        assertThat(apply(Starter.DISCORD, "{\"type\":\"a\",\"data\":[1,{\"a\":2}]}").get("content").asString()).isEqualTo("a\n[1,{\"a\":2}]");
    }

    @Test
    void aNoticeIsASentenceAndALink() {
        String notice = "{\"type\":\"signalferry.endpoint.disabled\",\"data\":{\"consumer\":\"shop\",\"text\":\"It broke.\",\"link\":\"https://a.b/c\"}}";
        assertThat(apply(Starter.DISCORD, notice).get("content").asString()).isEqualTo("It broke.\nhttps://a.b/c");
        assertThat(apply(Starter.SLACK, notice).at("/blocks/0/text/text").asString()).isEqualTo("It broke.\nhttps://a.b/c");
        assertThat(apply(Starter.DISCORD, notice.replace("signalferry", "ferry")).get("content").asString()).startsWith("ferry.endpoint.disabled\nconsumer: shop");
    }

    @Test
    void knowsWhoNeedsATemplate() {
        assertThat(Starter.of("https://hooks.slack.com/services/T0/B0/x")).contains(Starter.SLACK);
        assertThat(Starter.of("https://discord.com/api/webhooks/1/x")).contains(Starter.DISCORD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.com/hooks.slack.com/", "https://hooks.slack.com.example.com/", "https://discord.com/", ""})
    void everybodyElseGetsTheUsualBody(String url) {
        assertThat(Starter.of(url)).isEmpty();
    }
}
