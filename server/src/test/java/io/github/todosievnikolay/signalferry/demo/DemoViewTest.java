package io.github.todosievnikolay.signalferry.demo;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.dashboard.DeliveryRow.State;
import io.github.todosievnikolay.signalferry.demo.DemoView.Attempt;
import io.github.todosievnikolay.signalferry.demo.DemoView.Event;
import io.github.todosievnikolay.signalferry.demo.DemoView.Hint;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DemoViewTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");

    private static DemoView view(boolean down, Event... events) {
        return DemoView.of(down, List.of(events), NOW);
    }

    private static Event event(State state, int attempts, Duration untilNext) {
        return new Event(UUID.randomUUID(), 4711, state, state.label(), IntStream.rangeClosed(1, attempts)
                .mapToObj(number -> new Attempt(number, state == State.DELIVERED && number == attempts, 200, null,
                        Duration.ZERO, 5)).toList(), NOW.plus(untilNext), null, "{}");
    }

    @Test
    void theHintLeadsThroughTheDemo() {
        assertThat(view(false).hint()).isEqualTo(Hint.SEND);
        assertThat(view(false, event(State.WAITING, 0, Duration.ZERO)).hint()).isEqualTo(Hint.ON_THE_WAY);
        assertThat(view(false, event(State.SENDING, 0, Duration.ZERO)).hint()).isEqualTo(Hint.ON_THE_WAY);
        assertThat(view(false, event(State.DELIVERED, 1, Duration.ZERO)).hint()).isEqualTo(Hint.TAKE_DOWN);
        assertThat(view(true, event(State.DELIVERED, 1, Duration.ZERO)).hint()).isEqualTo(Hint.SEND_TO_BROKEN);
        assertThat(view(true, event(State.WAITING, 1, Duration.ofSeconds(5))).hint()).isEqualTo(Hint.REPAIR);
        assertThat(view(false, event(State.WAITING, 1, Duration.ofSeconds(4))).hint()).isEqualTo(Hint.WAIT);
        assertThat(view(false, event(State.WAITING, 2, Duration.ofMinutes(5))).hint()).isEqualTo(Hint.SEND_NOW);
        assertThat(view(false, event(State.DELIVERED, 2, Duration.ZERO)).hint()).isEqualTo(Hint.ARRIVED_LATER);
    }

    @Test
    void thePageLooksAgainWhenThereCanBeSomethingNew() {
        Event done = event(State.DELIVERED, 1, Duration.ZERO);

        assertThat(view(false, done).refresh()).isNull();
        assertThat(view(false, event(State.SENDING, 0, Duration.ofMinutes(1)), done).refresh()).isEqualTo(300);
        assertThat(view(false, event(State.WAITING, 1, Duration.ofSeconds(-3))).refresh()).isEqualTo(300);
        assertThat(view(true, event(State.WAITING, 1, Duration.ofSeconds(5))).refresh()).isEqualTo(5300);
        assertThat(view(true, event(State.WAITING, 2, Duration.ofMinutes(5))).refresh()).isEqualTo(15000);
        assertThat(view(true, event(State.WAITING, 1, Duration.ofSeconds(5)), event(State.WAITING, 2, Duration.ofMinutes(5)))
                .refresh()).isEqualTo(5300);
    }
}
