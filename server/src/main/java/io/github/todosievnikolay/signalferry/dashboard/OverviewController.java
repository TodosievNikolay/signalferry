package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.account.EmailConfirmations;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.delivery.Delivery;
import io.github.todosievnikolay.signalferry.usage.UsageService;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@HtmlController
class OverviewController {

    private static final int LIST = 6;

    private final DashboardQueries queries;
    private final EmailConfirmations confirmations;
    private final DashboardProperties properties;
    private final UsageService usage;

    OverviewController(DashboardQueries queries, EmailConfirmations confirmations, DashboardProperties properties,
            UsageService usage) {
        this.queries = queries;
        this.confirmations = confirmations;
        this.properties = properties;
        this.usage = usage;
    }

    @GetMapping("/app")
    String overview(@AuthenticationPrincipal Member member, @RequestParam(defaultValue = "DAY") DashboardQueries.Range range,
            Model model) {
        DashboardQueries.Setup setup = queries.setup(member.tenantId());
        model.addAttribute("setup", setup);
        model.addAttribute("unconfirmed", confirmations.isMissing(member));
        model.addAttribute("apiUrl", properties.link(""));
        if (!setup.message()) {
            return "start";
        }
        DashboardQueries.Period period = queries.period(member.tenantId(), range);
        model.addAttribute("usage", usage.of(member.tenantId()));
        model.addAttribute("period", period);
        model.addAttribute("ranges", DashboardQueries.Range.values());
        model.addAttribute("chart", ColumnChart.of(period.slots()));
        model.addAttribute("troubles", queries.troubles(member.tenantId(), LIST));
        model.addAttribute("failed", queries.deliveries(member.tenantId(),
                new DashboardQueries.DeliveryFilter(null, null, Delivery.Status.FAILED), null, LIST).data());
        return "overview";
    }

    /** Without this an unknown page would answer with the JSON error of the API. */
    @GetMapping({"/app/**", "/portal/**"})
    String unknown() {
        throw new NotFoundException("page");
    }
}
