package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.delivery.Delivery;
import io.github.todosievnikolay.signalferry.delivery.DeliveryService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointStatus;
import io.github.todosievnikolay.signalferry.message.MessageService;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A delivery with everything a table row shows.
 *
 * @param blocked          an earlier delivery with the same ordering key has to be finished first
 * @param leased           a node is sending it right now
 * @param dueAt            only useful while the delivery is pending
 * @param circuitOpenUntil of the endpoint
 */
public record DeliveryRow(UUID id, UUID messageId, String eventType, boolean test, UUID endpointId, String url, String consumerKey,
        @Nullable String orderingKey, Delivery.Status status, boolean blocked, boolean leased, int attempts, Instant dueAt, @Nullable Integer lastStatusCode,
        @Nullable String lastError, Instant createdAt, EndpointStatus endpointStatus,
        @Nullable Instant circuitOpenUntil) {

    public enum State {
        DELIVERED("Delivered", Flag.GOOD),
        SENDING("Sending", Flag.RUNNING),
        WAITING("Waiting", Flag.WAITING),
        IN_LINE("In line", Flag.WAITING),
        ON_HOLD("On hold", Flag.OFF),
        FAILED("Failed", Flag.BAD);

        private final String label;
        private final Flag flag;

        State(String label, Flag flag) {
            this.label = label;
            this.flag = flag;
        }

        public String label() {
            return label;
        }

        public Flag flag() {
            return flag;
        }
    }

    /** A test that looks like a real event. The other tests have a name that says it. */
    public boolean example() {
        return test && !eventType.equals(MessageService.TEST_EVENT);
    }

    /** "Waiting" would sound as if nothing had been tried yet. */
    public String label() {
        return state() == State.WAITING && attempts > 0 ? "Retrying" : state().label();
    }

    public State state() {
        return switch (status) {
            case SUCCEEDED -> State.DELIVERED;
            case FAILED -> State.FAILED;
            case PENDING -> {
                if (leased) {
                    yield State.SENDING;
                }
                if (endpointStatus != EndpointStatus.ACTIVE) {
                    yield State.ON_HOLD;
                }
                yield blocked ? State.IN_LINE : State.WAITING;
            }
        };
    }

    /** The earliest moment of the next attempt: a resting endpoint holds back deliveries that are already due. */
    public Instant nextAttemptAt() {
        return circuitOpenUntil != null && circuitOpenUntil.isAfter(dueAt) ? circuitOpenUntil : dueAt;
    }

    /** Somebody has given it up before all attempts were used. */
    public boolean skipped() {
        return status == Delivery.Status.FAILED && DeliveryService.SKIPPED.equals(lastError);
    }

    public boolean finished() {
        return status != Delivery.Status.PENDING;
    }
}
