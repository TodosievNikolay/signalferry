package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.message.EventType;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * One check box in the form of an endpoint.
 *
 * @param value the name of an event, or a prefix followed by {@code .*}
 * @param type  the description of the event; null for a prefix, and for an event that is not in the list
 * @param source whether it stands for everything that comes in through a source of this consumer
 */
public record EventChoice(String value, @Nullable EventType type, boolean source, boolean checked) {

    private static final String ANY = ".*";

    public boolean group() {
        return value.endsWith(ANY);
    }

    /**
     * All events of the list, a common prefix wherever there are several of them, every source, and what the endpoint has already
     * chosen: nobody should lose something by saving a form in which it was not mentioned.
     */
    static List<EventChoice> of(List<EventType> catalogue, List<String> sources, List<String> chosen) {
        // the asterisk comes before letters and digits, so each prefix is above its events
        Map<String, @Nullable EventType> lines = new TreeMap<>();
        catalogue.stream().map(EventType::name).filter(name -> name.contains("."))
                .collect(Collectors.groupingBy(name -> name.substring(0, name.indexOf('.')), Collectors.counting()))
                .forEach((word, count) -> {
                    if (count > 1) {
                        lines.put(word + ANY, null);
                    }
                });
        Set<String> fromSources = sources.stream().map(source -> source + ANY).collect(Collectors.toSet());
        fromSources.forEach(value -> lines.put(value, null));
        chosen.forEach(value -> lines.put(value, null));
        catalogue.forEach(type -> lines.put(type.name(), type));
        return lines.entrySet().stream()
                .map(line -> new EventChoice(line.getKey(), line.getValue(), fromSources.contains(line.getKey()),
                        chosen.contains(line.getKey()))).toList();
    }
}
