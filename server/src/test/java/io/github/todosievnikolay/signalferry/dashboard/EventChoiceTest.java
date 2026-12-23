package io.github.todosievnikolay.signalferry.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.message.EventType;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class EventChoiceTest {

    private static List<EventType> catalogue(String... names) {
        return Stream.of(names).map(name -> new EventType(name, "", null)).toList();
    }

    @Test
    void eventsWithTheSameBeginningAreAGroup() {
        assertThat(EventChoice.of(catalogue("a.x", "order-item.x", "order.created", "order.item.added", "ping", "ping-2"), List.of()))
                .extracting(EventChoice::value)
                .containsExactly("a.x", "order-item.x", "order.*", "order.created", "order.item.added", "ping", "ping-2");
    }

    @Test
    void nothingThatWasChosenDisappears() {
        List<EventChoice> choices = EventChoice.of(catalogue("a.x", "a.y"), List.of("a.y", "a.gone", "b.*", "a.*"));

        assertThat(choices).filteredOn(EventChoice::checked).extracting(EventChoice::value)
                .containsExactly("a.*", "a.gone", "a.y", "b.*");
        assertThat(choices).filteredOn(choice -> !choice.checked()).extracting(EventChoice::value).containsExactly("a.x");
        assertThat(choices).filteredOn(choice -> choice.type() != null).extracting(EventChoice::value).containsExactly("a.x", "a.y");
        assertThat(choices).filteredOn(EventChoice::group).extracting(EventChoice::value).containsExactly("a.*", "b.*");
    }
}
