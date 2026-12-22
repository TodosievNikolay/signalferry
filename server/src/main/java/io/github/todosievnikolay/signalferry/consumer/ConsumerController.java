package io.github.todosievnikolay.signalferry.consumer;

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

    record PutConsumerRequest(@NotNull @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String name) {
    }

    @PutMapping("/{consumer}")
    Consumer put(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @Valid @RequestBody PutConsumerRequest request) {
        return consumers.put(caller.tenantId(), consumer, request.name());
    }

    @GetMapping("/{consumer}")
    Consumer get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer) {
        return consumers.get(caller.tenantId(), consumer);
    }

    @GetMapping
    Page<Consumer> list(@AuthenticationPrincipal TenantPrincipal caller, @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return consumers.list(caller.tenantId(), cursor, limit);
    }

    @DeleteMapping("/{consumer}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer) {
        consumers.delete(caller.tenantId(), consumer);
    }
}
