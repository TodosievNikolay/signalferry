package io.github.todosievnikolay.signalferry.template;

import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the body of a webhook looks like for a receiver that does not understand the usual one. A template is JSON with
 * placeholders in its texts, for example {@code {"text": "Order {{ data.id }} is paid"}}.
 *
 * <p>Strangers write templates, and they run in this process. So there is nothing in them that could take long or reach
 * something else than the event: no conditions, no loops, no functions, and a limit for what comes out. The values go
 * into finished JSON and not into its text, so whatever an event contains, it cannot change the structure of the body.
 */
public final class BodyTemplate {

    /** Characters, with the spaces and line breaks that somebody has typed. */
    public static final int MAX_LENGTH = 10_000;
    /** Characters that a body may have more than the event. So a template cannot make a flood out of small events. */
    static final int MAX_GROWTH = 64 * 1024;
    /** How many values may be looked at. Only {@code *} can come near it. */
    static final int MAX_STEPS = 200_000;

    private final JsonMapper json;
    private final Part root;

    private BodyTemplate(JsonMapper json, Part root) {
        this.json = json;
        this.root = root;
    }

    /** A piece of the template that knows what to write. */
    private sealed interface Part {

        record Fixed(JsonNode value) implements Part {
        }

        record Members(Map<String, Part> parts) implements Part {
        }

        record Elements(List<Part> parts) implements Part {
        }

        /** A text that is nothing but one placeholder: the value keeps its type. */
        record Value(Placeholder placeholder) implements Part {
        }

        /** @param pieces of the type String or Placeholder */
        record Text(List<Object> pieces) implements Part {
        }
    }

    /**
     * @param missing what the template asks for and this event does not have
     */
    public record Result(String body, Set<String> missing) {
    }

    /** @throws TemplateException if somebody has to correct the template */
    public static BodyTemplate parse(JsonMapper json, String text) {
        if (text.length() > MAX_LENGTH) {
            throw new TemplateException("the template is longer than " + MAX_LENGTH + " characters");
        }
        try {
            JsonNode tree = json.readTree(text);
            if (tree.isMissingNode()) {
                throw new TemplateException("the template is empty");
            }
            return new BodyTemplate(json, part(tree));
        } catch (JacksonException e) {
            // too many levels are the only mistake without a place
            throw new TemplateException(e.getLocation() == null ? "the template has too many levels"
                    : "the template is not JSON; look at line " + e.getLocation().getLineNr());
        }
    }

    private static Part part(JsonNode node) {
        if (node.isObject()) {
            Map<String, Part> parts = new LinkedHashMap<>();
            node.forEachEntry((name, value) -> {
                if (name.contains(PlaceholderReader.OPEN)) {
                    throw new TemplateException("placeholders work in values only, not in the name \"" + name + "\"");
                }
                parts.put(name, part(value));
            });
            return new Part.Members(parts);
        }
        if (node.isArray()) {
            return new Part.Elements(node.valueStream().map(BodyTemplate::part).toList());
        }
        if (!node.isString()) {
            return new Part.Fixed(node);
        }
        List<Object> pieces = new PlaceholderReader(node.stringValue()).pieces();
        if (pieces.size() == 1 && pieces.getFirst() instanceof Placeholder placeholder) {
            return new Part.Value(placeholder);
        }
        return pieces.stream().allMatch(String.class::isInstance) ? new Part.Fixed(node) : new Part.Text(pieces);
    }

    /**
     * @param event     the usual body, see Envelope
     * @param messageId available as {@code id}: other receivers know nothing of the header webhook-id, but they need
     *                  something to recognize an event that arrives twice
     * @throws TemplateException if too much comes out
     */
    public Result apply(String event, UUID messageId) {
        ObjectNode values = (ObjectNode) json.readTree(event);
        values.put("id", messageId.toString());
        if (!values.has("test")) {
            values.put("test", false);
        }
        Run run = new Run(values, new Body(event.length() + MAX_GROWTH));
        try (JsonGenerator out = json.createGenerator(run.body)) {
            run.write(root, out);
        } catch (JacksonException e) {
            // the event and the template together can have more levels than one of them
            throw new TemplateException("the template and this event have too many levels together");
        }
        return new Result(run.body.toString(), run.missing);
    }

    /** One event on its way through the template. */
    private final class Run {

        private final ObjectNode event;
        private final Body body;
        private final Set<String> missing = new LinkedHashSet<>();
        private int steps;

        Run(ObjectNode event, Body body) {
            this.event = event;
            this.body = body;
        }

        void write(Part part, JsonGenerator out) {
            switch (part) {
                case Part.Fixed(JsonNode value) -> out.writeTree(value);
                case Part.Value(Placeholder placeholder) -> out.writeTree(valueOf(placeholder));
                case Part.Elements(List<Part> parts) -> {
                    out.writeStartArray();
                    parts.forEach(element -> write(element, out));
                    out.writeEndArray();
                }
                case Part.Members(Map<String, Part> parts) -> {
                    out.writeStartObject();
                    parts.forEach((name, member) -> {
                        out.writeName(name);
                        write(member, out);
                    });
                    out.writeEndObject();
                }
                case Part.Text(List<Object> pieces) -> {
                    StringBuilder text = new StringBuilder();
                    for (Object piece : pieces) {
                        if (piece instanceof Placeholder placeholder) {
                            append(valueOf(placeholder), text);
                        } else {
                            text.append(piece);
                        }
                    }
                    out.writeString(text.toString());
                }
            }
        }

        private JsonNode valueOf(Placeholder placeholder) {
            List<String> absent = new ArrayList<>();
            for (Placeholder.Choice choice : placeholder.choices()) {
                switch (choice) {
                    case Placeholder.Constant(String text) -> {
                        return json.getNodeFactory().stringNode(text);
                    }
                    case Placeholder.Path path -> {
                        JsonNode found = find(event, path.steps());
                        if (found == null) {
                            absent.add(path.source());
                        } else if (!found.isNull()) {
                            return found;
                        }
                    }
                }
            }
            missing.addAll(absent);
            return json.getNodeFactory().nullNode();
        }

        private @Nullable JsonNode find(JsonNode from, List<Placeholder.Step> path) {
            JsonNode at = from;
            for (int i = 0; i < path.size(); i++) {
                countSteps(1);
                Placeholder.Step step = path.get(i);
                if (step.every()) {
                    return at.isArray() ? findInEvery((ArrayNode) at, path.subList(i + 1, path.size())) : null;
                }
                at = at.isArray() ? step.index() < 0 ? null : at.get(step.index()) : at.get(step.name());
                if (at == null) {
                    return null;
                }
            }
            return at;
        }

        /** One list, also if there are lists in the list. */
        private @Nullable JsonNode findInEvery(ArrayNode list, List<Placeholder.Step> rest) {
            boolean lists = rest.stream().anyMatch(Placeholder.Step::every);
            ArrayNode all = json.createArrayNode();
            boolean any = list.isEmpty();
            for (JsonNode element : list) {
                countSteps(1);
                JsonNode found = find(element, rest);
                if (found != null && lists) {
                    countSteps(found.size());
                    all.addAll((ArrayNode) found);
                } else if (found != null) {
                    all.add(found);
                }
                any |= found != null;
            }
            return any ? all : null;
        }

        private void countSteps(int amount) {
            steps += amount;
            if (steps > MAX_STEPS) {
                throw new TemplateException("the lists in this event are too long for the template");
            }
        }

        /** What a person would like to read: simple values without quotation marks, and lists of them with commas. */
        private void append(JsonNode value, StringBuilder text) {
            if (value.isArray() && value.valueStream().noneMatch(JsonNode::isContainer)) {
                String separator = "";
                for (JsonNode element : value) {
                    append(element, text.append(separator));
                    separator = ", ";
                }
            } else if (!value.isNull()) {
                text.append(value.isContainer() ? json.writeValueAsString(value) : value.asString());
            }
            body.checkLength(text.length());
        }
    }

    /** Stops in the middle, before a small template has filled the memory. */
    private static final class Body extends Writer {

        private final int limit;
        private final StringBuilder text = new StringBuilder();

        Body(int limit) {
            this.limit = limit;
        }

        void checkLength(int length) {
            if (length > limit) {
                throw new TemplateException("the template makes more than " + limit / 1024 + " KB of this event");
            }
        }

        @Override
        public void write(char[] buffer, int offset, int length) {
            checkLength(text.length() + length);
            text.append(buffer, offset, length);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }
}
