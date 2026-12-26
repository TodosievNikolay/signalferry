package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.source.Sender;
import io.github.todosievnikolay.signalferry.source.Source;
import io.github.todosievnikolay.signalferry.source.SourceService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Sources of a consumer. They are not in the portal: a customer receives events, and the company decides where they come from. */
@HtmlController
@RequestMapping("/app/consumers/{consumer}/sources")
class SourcePages {

    private static final int RECENT = 10;

    private final SourceService sources;
    private final ConsumerService consumers;
    private final DashboardQueries queries;

    SourcePages(SourceService sources, ConsumerService consumers, DashboardQueries queries) {
        this.sources = sources;
        this.consumers = consumers;
        this.queries = queries;
    }

    @GetMapping("/new")
    @RequiresRole(Role.EDITOR)
    String create(@RequestAttribute Scope scope, Model model) {
        return form(scope, Sender.GITHUB, "", Map.of(), model);
    }

    /** A secret from us is in the answer itself and not behind a redirect, because it is shown once and must not end up in the session. */
    @PostMapping("/new")
    String create(@RequestAttribute Scope scope, @RequestParam Sender sender, @RequestParam String name, Model model,
            HttpServletResponse response, RedirectAttributes redirect) {
        String chosen = name.isBlank() ? Objects.requireNonNullElse(sender.usualName(), "") : name.strip();
        String error;
        if (chosen.isEmpty()) {
            error = "Give it a name, for example that of the program that sends.";
        } else {
            try {
                SourceService.WithSecret created = sources.create(scope.tenantId(), scope.requiredConsumer(), chosen, sender);
                if (created.secret() != null) {
                    return secret(scope, created, "Source added", model);
                }
                redirect.addFlashAttribute("notice", "Source added. Two steps are left.");
                return "redirect:" + path(scope, created.source().id());
            } catch (InvalidRequestException | ConflictException e) {
                error = EndpointPages.sentence(e.getMessage());
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return form(scope, sender, name, Map.of("name", error), model);
    }

    @GetMapping("/{id}")
    String show(@RequestAttribute Scope scope, @PathVariable UUID id, Model model) {
        return show(scope, id, null, model);
    }

    private String show(Scope scope, UUID id, @Nullable String error, Model model) {
        Source source = sources.get(scope.tenantId(), scope.requiredConsumer(), id);
        model.addAttribute("consumer", consumers.get(scope.tenantId(), scope.requiredConsumer()));
        model.addAttribute("source", source);
        model.addAttribute("state", SourceState.of(source));
        List<DashboardQueries.ReceivedEvent> events =
                queries.received(scope.tenantId(), scope.requiredConsumer(), source.name(), RECENT);
        model.addAttribute("events", events);
        model.addAttribute("lastEvent", lastEvent(source, events));
        model.addAttribute("ignored", !events.isEmpty() && events.getFirst().deliveries() == 0);
        model.addAttribute("error", error);
        return "source";
    }

    /** The time of the source itself is exact to about a minute, and next to the list this looks like a mistake. */
    private static @Nullable Instant lastEvent(Source source, List<DashboardQueries.ReceivedEvent> events) {
        Instant noted = source.lastReceivedAt();
        if (noted == null || events.isEmpty() || noted.isAfter(events.getFirst().at())) {
            return noted;
        }
        return events.getFirst().at();
    }

    /** @param secret what the sender shows; missing if the new one comes from us */
    @PostMapping("/{id}/secret")
    String setSecret(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam(required = false) @Nullable String secret,
            Model model, HttpServletResponse response, RedirectAttributes redirect) {
        SourceService.WithSecret changed;
        try {
            changed = sources.setSecret(scope.tenantId(), scope.requiredConsumer(), id, secret == null ? null : secret.strip());
        } catch (InvalidRequestException e) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return show(scope, id, EndpointPages.sentence(e.getMessage()), model);
        }
        if (changed.secret() != null) {
            return secret(scope, changed, changed.source().sender() == Sender.OTHER ? "New address" : "New secret", model);
        }
        redirect.addFlashAttribute("notice", "Secret saved. From now on, requests need a signature that was made with it.");
        return "redirect:" + path(scope, id);
    }

    @PostMapping("/{id}/delete")
    String delete(@RequestAttribute Scope scope, @PathVariable UUID id, RedirectAttributes redirect) {
        sources.delete(scope.tenantId(), scope.requiredConsumer(), id);
        redirect.addFlashAttribute("notice", "Source deleted. Its address does not accept anything any more.");
        return "redirect:" + scope.home(scope.requiredConsumer());
    }

    private static String path(Scope scope, UUID id) {
        return scope.source(scope.requiredConsumer(), id);
    }

    private String form(Scope scope, Sender sender, String name, Map<String, String> errors, Model model) {
        model.addAttribute("consumer", consumers.get(scope.tenantId(), scope.requiredConsumer()));
        model.addAttribute("senders", Sender.values());
        model.addAttribute("sender", sender);
        model.addAttribute("name", name);
        model.addAttribute("errors", errors);
        return "source-form";
    }

    private static String secret(Scope scope, SourceService.WithSecret created, String title, Model model) {
        model.addAttribute("consumerKey", scope.requiredConsumer());
        model.addAttribute("source", created.source());
        model.addAttribute("url", created.url());
        model.addAttribute("secret", created.secret());
        model.addAttribute("title", title);
        return "source-secret";
    }
}
