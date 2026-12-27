package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.account.EmailConfirmations;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.delivery.Delivery;
import io.github.todosievnikolay.signalferry.usage.UsageService;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@HtmlController
class OverviewController {

    private static final int LIST = 6;
    private static final int LONG_LIST = 200;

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
        addTroubles(member, LIST, model);
        model.addAttribute("failed", queries.deliveries(member.tenantId(),
                new DashboardQueries.DeliveryFilter(null, null, Delivery.Status.FAILED), null, LIST).data());
        return "overview";
    }

    /** Where notices about several endpoints lead. */
    @GetMapping("/app/problems")
    String problems(@AuthenticationPrincipal Member member, Model model) {
        addTroubles(member, LONG_LIST, model);
        return "problems";
    }

    private void addTroubles(Member member, int limit, Model model) {
        List<DashboardQueries.Trouble> troubles = queries.troubles(member.tenantId(), limit + 1);
        model.addAttribute("troubles", troubles.subList(0, Math.min(limit, troubles.size())));
        model.addAttribute("moreTroubles", troubles.size() > limit);
    }

    /** Without this an unknown page would answer with the JSON error of the API. */
    @GetMapping({"/app/**", "/portal/**"})
    String unknown() {
        throw new NotFoundException("page");
    }
}
