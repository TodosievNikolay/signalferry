package io.github.todosievnikolay.signalferry.template;

import io.github.todosievnikolay.signalferry.message.NoticeType;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Templates to start with, made from an event so that they show something useful at once. */
public enum Starter {

    /**
     * The text is of the type plain_text, where Slack does not look for commands. Otherwise somebody could call the whole
     * channel by putting {@code <!channel>} into the name of an order.
     */
    SLACK("Slack", List.of("https://hooks.slack.com/"), """
            {
              "text": "{{ type }}",
              "blocks": [
                {
                  "type": "section",
                  "text": {
                    "type": "plain_text",
                    "text": %s
                  }
                }
              ]
            }"""),
    /** Without allowed_mentions a value such as {@code @everyone} would call everybody. */
    DISCORD("Discord", List.of("https://discord.com/api/webhooks/", "https://discordapp.com/api/webhooks/"), """
            {
              "content": %s,
              "allowed_mentions": { "parse": [] }
            }"""),
    /** The body that everybody gets without a template. */
    USUAL("Usual body", List.of(), """
            {
              "type": "{{ type }}",
              "timestamp": "{{ timestamp }}",
              "data": "{{ data }}"
            }""");

    private static final int MAX_FIELDS = 6;
    /** Every notice has a sentence for people. A short test has only a message. */
    private static final String NOTICE = "{{ data.text ?? data.message }}\n{{ data.link }}";

    private final String label;
    private final List<String> urls;
    private final String template;

    Starter(String label, List<String> urls, String template) {
        this.label = label;
        this.urls = urls;
        this.template = template;
    }

    public String label() {
        return label;
    }

    /** A receiver that is known to refuse the usual body. */
    public static Optional<Starter> of(String url) {
        for (Starter starter : values()) {
            if (starter.urls.stream().anyMatch(url::startsWith)) {
                return Optional.of(starter);
            }
        }
        return Optional.empty();
    }

    /** @param event the usual body, see Envelope */
    public String template(JsonMapper json, String event) {
        JsonNode body = json.readTree(event);
        if (NoticeType.isNotice(body.path("type").asString(""))) {
            return forNotices(json);
        }
        List<String> lines = new ArrayList<>();
        addFields(body.path("data"), "", true, lines);
        String fields = lines.isEmpty() ? "{{ data }}" : String.join("\n", lines);
        return fill(json, "{{ type }}\n" + fields);
    }

    /** One template for all of them, see {@link NoticeType}. */
    public String forNotices(JsonMapper json) {
        return fill(json, NOTICE);
    }

    private String fill(JsonMapper json, String text) {
        return template.replace("%s", json.writeValueAsString(text));
    }

    /** One line for every simple value, also for those of the objects in it. */
    private static void addFields(JsonNode object, String path, boolean deeper, List<String> lines) {
        object.forEachEntry((name, value) -> {
            // the others would need quotation marks, and a name could even look like a placeholder
            if (!name.matches("[A-Za-z0-9_-]+")) {
                return;
            }
            if (value.isObject() && deeper) {
                addFields(value, path + name + ".", false, lines);
            } else if (!value.isContainer() && lines.size() < MAX_FIELDS) {
                lines.add(path + name + ": {{ data." + path + name + " }}");
            }
        });
    }
}
