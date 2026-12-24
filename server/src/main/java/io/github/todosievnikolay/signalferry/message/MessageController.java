package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@Tag(name = "Messages")
class MessageController {

    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final MessageService messages;

    MessageController(MessageService messages) {
        this.messages = messages;
    }

    record SendMessageRequest(
            @NotNull @Size(max = EventTypes.MAX_LENGTH) @Pattern(regexp = EventTypes.NAME_PATTERN) String eventType,
            @NotNull JsonNode payload,
            @Nullable @Size(min = 1, max = 200) @Pattern(regexp = "[^\\x00]*") String orderingKey) {
    }

    record SendMessageResponse(UUID id, int deliveries) {
    }

    /**
     * Accepts an event for delivery. Send an {@code Idempotency-Key} header to make retries of this call safe: the
     * same key with the same message returns the first result and does not send the webhook twice. A key is
     * remembered as long as its message is kept, see {@code GET /v1/limits}.
     *
     * <p>Events are sent at the same time and may overtake each other. If their order matters, give them the same
     * {@code orderingKey}, for example the number of the order they belong to: an endpoint gets the next one only after it
     * has accepted the one before, or after all attempts have failed. Send them one after the other yourself, too.
     */
    @PostMapping("/v1/consumers/{consumer}/messages")
    @NeedsRight(KeyRight.SEND)
    ResponseEntity<SendMessageResponse> send(@AuthenticationPrincipal TenantPrincipal caller,
            @PathVariable String consumer,
            @RequestHeader(name = "Idempotency-Key", required = false) @Size(min = 1, max = 200) String idempotencyKey,
            @Valid @RequestBody SendMessageRequest request) {
        MessageService.Accepted accepted = messages.accept(caller.tenantId(), caller.limits(), consumer,
                request.eventType(), request.payload(), request.orderingKey(), idempotencyKey);
        return ResponseEntity.accepted()
                .header(REPLAYED_HEADER, Boolean.toString(accepted.replayed()))
                .body(new SendMessageResponse(accepted.id(), accepted.deliveries()));
    }

    record TestRequest(
            @Nullable @Size(max = EventTypes.MAX_LENGTH) @Pattern(regexp = EventTypes.NAME_PATTERN) String eventType) {
    }

    /**
     * Sends a test to this endpoint only, whatever its event types are. With an {@code eventType}, it is the example from
     * your list of events, otherwise a short message of the type {@code signalferry.test}. The body of every test
     * contains {@code "test": true}.
     */
    @PostMapping("/v1/consumers/{consumer}/endpoints/{id}/test")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    MessageService.TestEvent test(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody(required = false) @Nullable TestRequest request) {
        return messages.sendTest(caller.tenantId(), consumer, id, request == null ? null : request.eventType());
    }

    @GetMapping("/v1/consumers/{consumer}/messages")
    @NeedsRight(KeyRight.READ)
    Page<Message> list(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return messages.list(caller.tenantId(), consumer, cursor, limit);
    }

    @GetMapping("/v1/messages/{id}")
    @NeedsRight(KeyRight.READ)
    Message get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return messages.get(caller.tenantId(), id);
    }
}
