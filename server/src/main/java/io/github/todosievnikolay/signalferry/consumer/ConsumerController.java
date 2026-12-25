package io.github.todosievnikolay.signalferry.consumer;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/consumers")
@Tag(name = "Consumers")
class ConsumerController {

    private final ConsumerService consumers;

    ConsumerController(ConsumerService consumers) {
        this.consumers = consumers;
    }

    /** @param name what you and your customer see in the dashboard and in the portal; may be empty */
    record PutConsumerRequest(@Schema(example = "Shop 42") @NotNull @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String name) {
    }

    /**
     * Create or rename a consumer. You choose the key: take the id that this customer has in your own application, for
     * example {@code shop-42}. It has 1 to 100 letters, digits, dots, dashes and underscores. Repeating the call changes
     * nothing, so you can make it before every message.
     */
    @PutMapping("/{consumer}")
    @NeedsRight({KeyRight.SEND, KeyRight.MANAGE})
    Consumer put(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @Valid @RequestBody PutConsumerRequest request) {
        return consumers.put(caller.tenantId(), consumer, request.name());
    }

    /**
     * Get one consumer.
     *
     * @throws NotFoundException there is no such consumer
     */
    @GetMapping("/{consumer}")
    @NeedsRight(KeyRight.READ)
    Consumer get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer) {
        return consumers.get(caller.tenantId(), consumer);
    }

    /** List all consumers. Newest first. */
    @GetMapping
    @NeedsRight(KeyRight.READ)
    Page<Consumer> list(@AuthenticationPrincipal TenantPrincipal caller, @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return consumers.list(caller.tenantId(), cursor, limit);
    }

    /**
     * Delete a consumer. This also deletes its endpoints, its messages and their deliveries, and ends all access to the
     * portal. It cannot be undone.
     *
     * @throws NotFoundException there is no such consumer
     */
    @DeleteMapping("/{consumer}")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer) {
        consumers.delete(caller.tenantId(), consumer);
    }
}
