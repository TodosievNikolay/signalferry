package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.NoticeType;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * What SignalFerry tells the team itself. This page only turns it on and off. The rest is what can be done with any
 * consumer.
 */
@HtmlController
class NoticePages {

    private static final String PAGE = "/app/notices";
    private static final int LIMIT = 20;

    private final ConsumerService consumers;
    private final EndpointService endpoints;
    private final DashboardQueries queries;

    NoticePages(ConsumerService consumers, EndpointService endpoints, DashboardQueries queries) {
        this.consumers = consumers;
        this.endpoints = endpoints;
        this.queries = queries;
    }

    @GetMapping(PAGE)
    String show(@AuthenticationPrincipal Member member, Model model) {
        Consumer consumer = consumers.forNotices(member.tenantId()).orElse(null);
        model.addAttribute("consumer", consumer);
        if (consumer != null) {
            model.addAttribute("rows",
                    EndpointRow.of(endpoints.list(member.tenantId(), consumer.key(), null, LIMIT).data(), queries));
        }
        model.addAttribute("types", NoticeType.list());
        return "notices";
    }

    @PostMapping(PAGE + "/on")
    String turnOn(@AuthenticationPrincipal Member member, RedirectAttributes redirect) {
        String consumer = consumers.createForNotices(member.tenantId()).key();
        redirect.addFlashAttribute("notice", "Notices are on. Now say where they should go.");
        return "redirect:/app/consumers/" + consumer + "/endpoints/new";
    }

    @PostMapping(PAGE + "/off")
    String turnOff(@AuthenticationPrincipal Member member, RedirectAttributes redirect) {
        consumers.deleteForNotices(member.tenantId());
        redirect.addFlashAttribute("notice", "Notices are off.");
        return "redirect:" + PAGE;
    }
}
