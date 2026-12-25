package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Deliveries")
class DeliveryController {

    private final DeliveryService deliveries;

    DeliveryController(DeliveryService deliveries) {
        this.deliveries = deliveries;
    }

    /** @param since deliveries of messages that you sent before this time stay as they are */
    record ReplayRequest(@NotNull Instant since) {
    }

    /** @param replayed how many deliveries are sent again */
    record ReplayResponse(int replayed) {
    }

    /**
     * List deliveries. Newest first. Every message makes one delivery for each endpoint that gets it. All filters are
     * optional and work together.
     *
     * @param messageId only the deliveries of this message
     * @param endpointId only the deliveries to this endpoint
     * @param status only deliveries that have arrived, have failed or are still being tried
     */
    @GetMapping("/v1/deliveries")
    @NeedsRight(KeyRight.READ)
    Page<Delivery> list(@AuthenticationPrincipal TenantPrincipal caller,
            @RequestParam(required = false) UUID messageId, @RequestParam(required = false) UUID endpointId,
            @RequestParam(required = false) Delivery.Status status, @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return deliveries.list(caller.tenantId(), new DeliveryService.Filter(messageId, endpointId, status), cursor, limit);
    }

    /**
     * Get one delivery with all its attempts. You see the status code, the error, the duration and the start of the
     * answer of each attempt.
     *
     * @param id the id of the delivery
     * @throws NotFoundException there is no such delivery
     */
    @GetMapping("/v1/deliveries/{id}")
    @NeedsRight(KeyRight.READ)
    Delivery.Details get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return deliveries.get(caller.tenantId(), id);
    }

    /**
     * Send a delivery again. It does not matter whether it has failed, has arrived or is waiting for its next attempt. It
     * is sent at once and gets all its attempts again.
     *
     * @param id the id of the delivery
     * @throws NotFoundException there is no such delivery
     * @throws ConflictException a request is running at this moment, or an earlier event with the same ordering key comes first
     */
    @PostMapping("/v1/deliveries/{id}/retry")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    Delivery retry(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return deliveries.retry(caller.tenantId(), id);
    }

    /**
     * Give a delivery up. It counts as failed at once, and the next event with the same ordering key can be sent. Without
     * this call it takes about three days until an event has failed for good.
     *
     * @param id the id of the delivery
     * @throws NotFoundException there is no such delivery
     * @throws ConflictException a request is running at this moment, or the delivery is already finished
     */
    @PostMapping("/v1/deliveries/{id}/skip")
    @NeedsRight(KeyRight.MANAGE)
    Delivery skip(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return deliveries.skip(caller.tenantId(), id);
    }

    /**
     * Send everything again that has failed at an endpoint. This is for the time after an outage, when the server of your
     * customer works again.
     *
     * @param id the id of the endpoint
     * @throws NotFoundException there is no such endpoint
     */
    @PostMapping("/v1/consumers/{consumer}/endpoints/{id}/replay-failed")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    ReplayResponse replayFailed(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody ReplayRequest request) {
        return new ReplayResponse(deliveries.replayFailed(caller.tenantId(), consumer, id, request.since()));
    }
}
