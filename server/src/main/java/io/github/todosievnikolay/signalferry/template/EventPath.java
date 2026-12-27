package io.github.todosievnikolay.signalferry.template;

import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Leads to a value in an event, for example {@code data.customer.name} or {@code data.items.*.price}.
 *
 * @param source as it was typed, for messages
 */
public record EventPath(String source, List<Step> steps) implements Placeholder.Choice {

    /**
     * One name between the dots.
     *
     * @param index the place in a list, or -1 if the name is no number
     * @param every all elements of a list
     */
    record Step(String name, int index, boolean every) {

        static final Step EVERY = new Step("*", -1, true);

        static Step to(String name) {
            return new Step(name, name.matches("0|[1-9][0-9]{0,8}") ? Integer.parseInt(name) : -1, false);
        }
    }

    private static final int DEEPEST_FIELD = 8;
    private static final int ELEMENTS_LOOKED_AT = 20;

    /**
     * Collects the paths to all simple values, to suggest them to somebody who is writing one.
     *
     * @param path  leads to the value, for example "data"
     * @param limit how many paths there may be in the end
     */
    public static void collect(JsonNode value, String path, Set<String> paths, int limit) {
        collect(value, path, paths, limit, 0);
    }

    private static void collect(JsonNode value, String path, Set<String> paths, int limit, int depth) {
        if (paths.size() >= limit || depth > DEEPEST_FIELD) {
            return;
        }
        if (value.isObject()) {
            value.forEachEntry((name, member) -> collect(member, path + "." + quoteIfNeeded(name), paths, limit, depth + 1));
        } else if (value.isArray() && value.valueStream().anyMatch(JsonNode::isContainer)) {
            value.valueStream().limit(ELEMENTS_LOOKED_AT).forEach(element -> collect(element, path + ".*", paths, limit, depth + 1));
        } else {
            paths.add(path);
        }
    }

    private static String quoteIfNeeded(String name) {
        return name.matches("[A-Za-z0-9_-]+") ? name : "'" + name.replace("'", "''") + "'";
    }

    /** @throws TemplateException if somebody has to correct it */
    public static EventPath parse(String text) {
        return new PlaceholderReader(text).wholePath();
    }

    /** The rest of the path for somebody who has already gone the first step. */
    public EventPath afterFirst() {
        return new EventPath(source, steps.subList(1, steps.size()));
    }

    /**
     * @param effort hears how many values are looked at, and can throw something when there are too many
     * @return with {@code *} a list of what was found; null if there is nothing at this place
     */
    public @Nullable JsonNode find(JsonNode from, IntConsumer effort) {
        return find(from, steps, effort);
    }

    private static @Nullable JsonNode find(JsonNode from, List<Step> path, IntConsumer effort) {
        JsonNode at = from;
        for (int i = 0; i < path.size(); i++) {
            effort.accept(1);
            Step step = path.get(i);
            if (step.every()) {
                return at.isArray() ? findInEvery((ArrayNode) at, path.subList(i + 1, path.size()), effort) : null;
            }
            at = at.isArray() ? step.index() < 0 ? null : at.get(step.index()) : at.get(step.name());
            if (at == null) {
                return null;
            }
        }
        return at;
    }

    /** One list, also if there are lists in the list. */
    private static @Nullable JsonNode findInEvery(ArrayNode list, List<Step> rest, IntConsumer effort) {
        boolean lists = rest.stream().anyMatch(Step::every);
        ArrayNode all = JsonNodeFactory.instance.arrayNode();
        boolean any = list.isEmpty();
        for (JsonNode element : list) {
            effort.accept(1);
            JsonNode found = find(element, rest, effort);
            if (found != null && lists) {
                effort.accept(found.size());
                all.addAll((ArrayNode) found);
            } else if (found != null) {
                all.add(found);
            }
            any |= found != null;
        }
        return any ? all : null;
    }
}
