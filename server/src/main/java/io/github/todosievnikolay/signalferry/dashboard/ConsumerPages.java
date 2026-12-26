package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.endpoint.Endpoint;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.portal.PortalAccess;
import io.github.todosievnikolay.signalferry.source.Source;
import io.github.todosievnikolay.signalferry.source.SourceService;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@HtmlController
class ConsumerPages {

    private static final int LIMIT = 50;
    private static final int MAX_NAME = 200;
    private static final List<Integer> PORTAL_HOURS = List.of(1, 24, 168);

    private final DashboardQueries queries;
    private final ConsumerService consumers;
    private final EndpointService endpoints;
    private final SourceService sources;
    private final PortalAccess portal;

    ConsumerPages(DashboardQueries queries, ConsumerService consumers, EndpointService endpoints, SourceService sources,
            PortalAccess portal) {
        this.queries = queries;
        this.consumers = consumers;
        this.endpoints = endpoints;
        this.sources = sources;
        this.portal = portal;
    }

    public record EndpointRow(Endpoint endpoint, EndpointState state, DashboardQueries.Counts counts) {
    }

    public record SourceRow(Source source, SourceState state) {
    }

    @GetMapping("/app/consumers")
    String list(@AuthenticationPrincipal Member member, @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) UUID cursor, Model model) {
        String text = search.replace("\0", "").strip();
        model.addAttribute("page", queries.consumers(member.tenantId(), text, cursor, LIMIT));
        model.addAttribute("search", text);
        model.addAttribute("firstPage", cursor == null);
        return "consumers";
    }

    /** Not below /app/consumers, where "new" is a possible key of a consumer. */
    @GetMapping("/app/new-consumer")
    @RequiresRole(Role.EDITOR)
    String create(Model model) {
        return form(model, "", "", Map.of());
    }

    @PostMapping("/app/new-consumer")
    String create(@AuthenticationPrincipal Member member, @RequestParam String key, @RequestParam String name,
            Model model, HttpServletResponse response, RedirectAttributes redirect) {
        String id = key.strip();
        String error = null;
        if (!id.matches(Consumer.KEY_PATTERN)) {
            error = "Use 1 to 100 letters, digits, dots, dashes or underscores, and start with a letter or a digit.";
        } else if (exists(member.tenantId(), id)) {
            // the API would rename it; in a form that is more likely a mistake
            error = "There is already a consumer with this id.";
        }
        if (error != null) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return form(model, key, name, Map.of("key", error));
        }
        consumers.put(member.tenantId(), id, name(name));
        redirect.addFlashAttribute("notice", "Consumer created. Next, add an endpoint for it.");
        return "redirect:/app/consumers/" + id;
    }

    /** The first page of the portal shows the same endpoints, but it needs no settings of the consumer. */
    @GetMapping({"/app/consumers/{consumer}", "/portal"})
    String show(@RequestAttribute Scope scope, @RequestParam(required = false) @Nullable UUID cursor, Model model) {
        String consumer = scope.requiredConsumer();
        model.addAttribute("consumer", consumers.get(scope.tenantId(), consumer));
        Page<Endpoint> page = endpoints.list(scope.tenantId(), consumer, cursor, LIMIT);
        Map<UUID, DashboardQueries.Counts> counts = queries.counts(page.data().stream().map(Endpoint::id).toList());
        List<EndpointRow> rows = page.data().stream().map(endpoint -> new EndpointRow(endpoint, EndpointPages.state(endpoint),
                counts.getOrDefault(endpoint.id(), DashboardQueries.Counts.NONE))).toList();
        model.addAttribute("rows", rows);
        model.addAttribute("nextCursor", page.nextCursor());
        model.addAttribute("firstPage", cursor == null);
        if (scope.portal()) {
            return "portal";
        }
        model.addAttribute("sources", sources.list(scope.tenantId(), consumer).stream()
                .map(source -> new SourceRow(source, SourceState.of(source))).toList());
        return "consumer";
    }

    /** Answers with the page itself, because the link is shown once and must not end up in the session. */
    @PostMapping("/app/consumers/{consumer}/portal-link")
    String createPortalLink(@AuthenticationPrincipal Member member, @PathVariable String consumer, @RequestParam int hours,
            Model model) {
        if (!PORTAL_HOURS.contains(hours)) {
            throw new InvalidRequestException("unknown period");
        }
        model.addAttribute("consumer", consumers.get(member.tenantId(), consumer));
        model.addAttribute("link", portal.createLink(member.tenantId(), consumer, null, Duration.ofHours(hours)));
        return "portal-link";
    }

    @PostMapping("/app/consumers/{consumer}/portal-end")
    String endPortalAccess(@AuthenticationPrincipal Member member, @PathVariable String consumer, RedirectAttributes redirect) {
        portal.endAll(member.tenantId(), consumer);
        redirect.addFlashAttribute("notice", "All links into the portal have ended, and everybody there is signed out.");
        return "redirect:/app/consumers/" + consumer;
    }

    @PostMapping("/app/consumers/{consumer}/rename")
    String rename(@AuthenticationPrincipal Member member, @PathVariable String consumer, @RequestParam String name,
            RedirectAttributes redirect) {
        consumers.get(member.tenantId(), consumer);
        consumers.put(member.tenantId(), consumer, name(name));
        redirect.addFlashAttribute("notice", "Name saved.");
        return "redirect:/app/consumers/" + consumer;
    }

    @PostMapping("/app/consumers/{consumer}/delete")
    String delete(@AuthenticationPrincipal Member member, @PathVariable String consumer, RedirectAttributes redirect) {
        consumers.delete(member.tenantId(), consumer);
        redirect.addFlashAttribute("notice", "Consumer " + consumer + " deleted.");
        return "redirect:/app/consumers";
    }

    private boolean exists(UUID tenantId, String key) {
        try {
            consumers.get(tenantId, key);
            return true;
        } catch (NotFoundException e) {
            return false;
        }
    }

    private static String name(String name) {
        String text = name.replace("\0", "").strip();
        return text.length() > MAX_NAME ? text.substring(0, MAX_NAME) : text;
    }

    private static String form(Model model, String key, String name, Map<String, String> errors) {
        model.addAttribute("key", key);
        model.addAttribute("name", name);
        model.addAttribute("errors", errors);
        return "new-consumer";
    }
}
