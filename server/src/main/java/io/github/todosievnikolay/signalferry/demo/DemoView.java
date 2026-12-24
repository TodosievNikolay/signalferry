package io.github.todosievnikolay.signalferry.demo;

import io.github.todosievnikolay.signalferry.dashboard.DeliveryRow;
import io.github.todosievnikolay.signalferry.dashboard.Flag;
import io.github.todosievnikolay.signalferry.delivery.Delivery;
import io.github.todosievnikolay.signalferry.delivery.Outcome;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The demo as the start page shows it.
 *
 * @param events  the newest first
 * @param refresh after how many milliseconds app.js should look again; null if nothing will change by itself
 * @param hint    what to try next
 */
public record DemoView(boolean down, List<Event> events, @Nullable Long refresh, Hint hint) {

    private static final Duration SENDING = Duration.ofMillis(300);
    private static final Duration LONGEST = Duration.ofSeconds(15);
    /** Nobody wants to look at a page for longer than that. */
    private static final Duration SOON = Duration.ofSeconds(10);

    public enum Hint { SEND, SEND_TO_BROKEN, ON_THE_WAY, TAKE_DOWN, REPAIR, WAIT, SEND_NOW, ARRIVED_LATER }

    /**
     * @param after how long after the event was stored the attempt began
     */
    public record Attempt(int number, boolean delivered, @Nullable Integer statusCode, @Nullable String error,
            Duration after, int durationMs) {
    }

    /**
     * @param headers what the receiver has checked, as it has told us in its answer; null if it has not got this event
     * @param body    exactly the text that was sent
     */
    public record Event(UUID id, int order, DeliveryRow.State state, String label, List<Attempt> attempts,
            Instant nextAttemptAt, @Nullable Map<String, String> headers, String body) {

        static Event of(DeliveryRow row, List<Delivery.Attempt> attempts, String body, JsonMapper json) {
            Map<String, String> headers = attempts.isEmpty() || attempts.getLast().outcome() != Outcome.DELIVERED ? null
                    : checkedHeaders(attempts.getLast().responseSnippet(), json);
            return new Event(row.id(), json.readTree(body).at("/data/orderId").asInt(), row.state(), row.label(),
                    attempts.stream().map(attempt -> new Attempt(attempt.number(), attempt.outcome() == Outcome.DELIVERED,
                            attempt.statusCode(), attempt.error(), since(row.createdAt(), attempt.startedAt()),
                            attempt.durationMs())).toList(),
                    row.nextAttemptAt(), headers, body);
        }

        /** The database and this server may have slightly different clocks. */
        private static Duration since(Instant start, Instant end) {
            Duration duration = Duration.between(start, end);
            return duration.isNegative() ? Duration.ZERO : duration;
        }

        private static @Nullable Map<String, String> checkedHeaders(@Nullable String answer, JsonMapper json) {
            try {
                JsonNode checked = json.readTree(answer == null ? "" : answer).path("checked");
                Map<String, String> headers = new LinkedHashMap<>();
                checked.properties().forEach(header -> headers.put(header.getKey(), header.getValue().asString()));
                return headers.isEmpty() ? null : headers;
            } catch (JacksonException e) {
                return null;
            }
        }

        /** Between the attempts, or in the short moment before the first one. */
        public boolean waiting() {
            return state == DeliveryRow.State.WAITING;
        }

        public boolean delivered() {
            return state == DeliveryRow.State.DELIVERED;
        }

        public long left() {
            return Math.max(0, Duration.between(Instant.now(), nextAttemptAt).toMillis());
        }
    }

    public Flag receiver() {
        return down ? Flag.BAD : Flag.GOOD;
    }

    static DemoView of(boolean down, List<Event> events, Instant now) {
        return new DemoView(down, events, refresh(events, now), hint(down, events, now));
    }

    private static @Nullable Long refresh(List<Event> events, Instant now) {
        return events.stream()
                .filter(event -> event.waiting() || event.state() == DeliveryRow.State.SENDING)
                .map(event -> event.waiting() ? Duration.between(now, event.nextAttemptAt()).plus(SENDING) : SENDING)
                .map(wait -> wait.compareTo(SENDING) < 0 ? SENDING : wait.compareTo(LONGEST) > 0 ? LONGEST : wait)
                .map(Duration::toMillis).min(Long::compare).orElse(null);
    }

    private static Hint hint(boolean down, List<Event> events, Instant now) {
        if (events.isEmpty()) {
            return down ? Hint.SEND_TO_BROKEN : Hint.SEND;
        }
        Event newest = events.getFirst();
        if (newest.delivered()) {
            if (down) {
                return Hint.SEND_TO_BROKEN;
            }
            return newest.attempts().size() > 1 ? Hint.ARRIVED_LATER : Hint.TAKE_DOWN;
        }
        if (!newest.waiting() || newest.attempts().isEmpty()) {
            return Hint.ON_THE_WAY;
        }
        if (down) {
            return Hint.REPAIR;
        }
        return newest.nextAttemptAt().isAfter(now.plus(SOON)) ? Hint.SEND_NOW : Hint.WAIT;
    }
}
