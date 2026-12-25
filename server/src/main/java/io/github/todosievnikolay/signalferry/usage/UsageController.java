package io.github.todosievnikolay.signalferry.usage;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Account")
class UsageController {

    private final UsageService usage;

    UsageController(UsageService usage) {
        this.usage = usage;
    }

    /** See how many messages you have sent in this month. The answer also says how many you may send. */
    @GetMapping("/v1/usage")
    @NeedsRight(KeyRight.READ)
    Usage usage(@AuthenticationPrincipal TenantPrincipal caller) {
        return usage.of(caller.tenantId());
    }
}
