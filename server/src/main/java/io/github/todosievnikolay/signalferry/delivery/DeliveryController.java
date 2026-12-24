package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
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

    record ReplayRequest(@NotNull Instant since) {
    }

    record ReplayResponse(int replayed) {
    }

    @GetMapping("/v1/deliveries")
    @NeedsRight(KeyRight.READ)
    Page<Delivery> list(@AuthenticationPrincipal TenantPrincipal caller,
            @RequestParam(required = false) UUID messageId, @RequestParam(required = false) UUID endpointId,
            @RequestParam(required = false) Delivery.Status status, @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return deliveries.list(caller.tenantId(), new DeliveryService.Filter(messageId, endpointId, status), cursor, limit);
    }

    /** The delivery with every attempt: status codes, errors, durations and the start of each answer. */
    @GetMapping("/v1/deliveries/{id}")
    @NeedsRight(KeyRight.READ)
    Delivery.Details get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return deliveries.get(caller.tenantId(), id);
    }

    @PostMapping("/v1/deliveries/{id}/retry")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    Delivery retry(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return deliveries.retry(caller.tenantId(), id);
    }

    /**
     * Gives a delivery up, so the next event with the same ordering key can be sent. Without this call it takes about three
     * days until an event has failed for good.
     */
    @PostMapping("/v1/deliveries/{id}/skip")
    @NeedsRight(KeyRight.MANAGE)
    Delivery skip(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        return deliveries.skip(caller.tenantId(), id);
    }

    @PostMapping("/v1/consumers/{consumer}/endpoints/{id}/replay-failed")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    ReplayResponse replayFailed(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody ReplayRequest request) {
        return new ReplayResponse(deliveries.replayFailed(caller.tenantId(), consumer, id, request.since()));
    }
}
