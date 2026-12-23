package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.usage.UsageService;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** What the company has used, what it may use, and which plans there are. */
@HtmlController
class UsagePages {

    private static final int MONTHS_BEFORE = 12;

    private final UsageService usage;
    private final LimitService limits;
    private final EndpointService endpoints;
    private final SignalFerryProperties properties;

    UsagePages(UsageService usage, LimitService limits, EndpointService endpoints, SignalFerryProperties properties) {
        this.usage = usage;
        this.limits = limits;
        this.endpoints = endpoints;
        this.properties = properties;
    }

    @GetMapping("/app/usage")
    String usage(@AuthenticationPrincipal Member member, Model model) {
        model.addAttribute("usage", usage.of(member.tenantId()));
        model.addAttribute("before", usage.before(member.tenantId(), MONTHS_BEFORE));
        model.addAttribute("limits", limits.of(member.tenantId()));
        model.addAttribute("endpoints", endpoints.count(member.tenantId()));
        model.addAttribute("plans", limits.plans());
        model.addAttribute("contact", properties.plansContact());
        return "usage";
    }
}
