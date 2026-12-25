package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.ContentTooLargeException;
import io.github.todosievnikolay.signalferry.web.MonthlyLimitException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import io.swagger.v3.oas.annotations.media.Schema;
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

    /**
     * @param eventType   what has happened: words of letters, digits, dashes and underscores with dots between them
     * @param payload     any JSON; the receiver finds it under {@code data}
     * @param orderingKey events with the same one arrive one after the other
     */
    record SendMessageRequest(
            @Schema(example = "order.paid") @NotNull @Size(max = EventTypes.MAX_LENGTH) @Pattern(regexp = EventTypes.NAME_PATTERN) String eventType,
            @Schema(example = "{\"id\": \"order-17\", \"total\": 25.5}") @NotNull JsonNode payload,
            @Schema(example = "order-17") @Nullable @Size(min = 1, max = 200) @Pattern(regexp = "[^\\x00]*") String orderingKey) {
    }

    /** @param deliveries how many endpoints get the message; 0 if none of them has chosen this event */
    record SendMessageResponse(UUID id, int deliveries) {
    }

    /**
     * Send an event to all endpoints of a consumer. As soon as you have the answer, the event is stored and cannot get lost. If
     * the server of your customer is down, SignalFerry tries again and again for about three days.
     *
     * <p>Send an {@code Idempotency-Key} header to make retries of this call safe: the same key with the same message returns
     * the first result and does not send the webhook twice. A key is remembered as long as its message is kept, see
     * {@code GET /v1/limits}.
     *
     * <p>Events are sent at the same time and may overtake each other. If their order matters, give them the same
     * {@code orderingKey}, for example the number of the order they belong to: an endpoint gets the next one only after it
     * has accepted the one before, or after all attempts have failed. Send them one after the other yourself, too.
     *
     * @param idempotencyKey an id of this event that you choose, for example {@code order-17-paid}
     * @throws NotFoundException there is no such consumer
     * @throws ConflictException this idempotency key was already used with a different message
     * @throws ContentTooLargeException the payload is larger than you may send
     * @throws MonthlyLimitException all messages of this month are used up
     * @throws TooManyRequestsException too many messages in a second; send it again after the time in {@code Retry-After}
     */
    @PostMapping("/v1/consumers/{consumer}/messages")
    @NeedsRight(KeyRight.SEND)
    @ResponseStatus(HttpStatus.ACCEPTED)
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

    /** @param eventType one from your list of event types that has an example */
    record TestRequest(
            @Nullable @Size(max = EventTypes.MAX_LENGTH) @Pattern(regexp = EventTypes.NAME_PATTERN) String eventType) {
    }

    /**
     * Send a test event to one endpoint. It arrives there whatever the event types of this endpoint are. With an
     * {@code eventType}, it is the example from your list of event types, otherwise a short message of the type
     * {@code signalferry.test}. The body of every test contains {@code "test": true}. Tests count like other messages.
     *
     * @param id the id of the endpoint
     * @throws NotFoundException there is no such endpoint
     * @throws ConflictException the endpoint is switched off
     * @throws MonthlyLimitException all messages of this month are used up
     * @throws TooManyRequestsException too many messages in a second; send it again after the time in {@code Retry-After}
     */
    @PostMapping("/v1/consumers/{consumer}/endpoints/{id}/test")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    MessageService.TestEvent test(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody(required = false) @Nullable TestRequest request) {
        return messages.sendTest(caller.tenantId(), consumer, id, request == null ? null : request.eventType());
    }

    /**
     * List the messages of a consumer. Newest first.
     *
     * @throws NotFoundException there is no such consumer
     */
    @GetMapping("/v1/consumers/{consumer}/messages")
    @NeedsRight(KeyRight.READ)
    Page<Message> list(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return messages.list(caller.tenantId(), consumer, cursor, limit);
    }

    /**
     * Get one message. Whether it has arrived is in its deliveries, see {@code GET /v1/deliveries}.
     *
     * @param id the id of the message
     * @throws NotFoundException there is no such message, or it was deleted because of its age
     */
    @GetMapping("/v1/messages/{id}")
    @NeedsRight(KeyRight.READ)
    Message get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return messages.get(caller.tenantId(), id);
    }
}
