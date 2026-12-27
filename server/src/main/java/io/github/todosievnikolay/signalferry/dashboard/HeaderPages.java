package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointHeaders;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import jakarta.servlet.http.HttpServletResponse;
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

/** The headers that an endpoint gets in addition. The page shows their names and never their values. */
@HtmlController
@RequestMapping({"/app/consumers/{consumer}/endpoints/{id}/headers", "/portal/endpoints/{id}/headers"})
class HeaderPages {

    private final EndpointService endpoints;
    private final ConsumerService consumers;

    HeaderPages(EndpointService endpoints, ConsumerService consumers) {
        this.endpoints = endpoints;
        this.consumers = consumers;
    }

    @GetMapping
    @RequiresRole(Role.EDITOR)
    String show(@RequestAttribute Scope scope, @PathVariable UUID id, Model model) {
        return page(scope, id, "", "", null, model);
    }

    @PostMapping
    String save(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam String name, @RequestParam String value,
            Model model, HttpServletResponse response, RedirectAttributes redirect) {
        try {
            change(scope, id, name.strip(), value.strip());
        } catch (InvalidRequestException e) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            // back to whoever has typed it, so that a small mistake does not cost the whole value
            return page(scope, id, name, value, EndpointPages.sentence(e.getMessage()), model);
        }
        redirect.addFlashAttribute("notice", "The header " + name.strip()
                + " is saved. Send a test event to see whether the receiver accepts it.");
        return "redirect:" + scope.endpoint(scope.requiredConsumer(), id);
    }

    @PostMapping("/remove")
    String remove(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam String name, RedirectAttributes redirect) {
        change(scope, id, name, null);
        redirect.addFlashAttribute("notice", "The header " + name + " is removed.");
        return "redirect:" + scope.headers(scope.requiredConsumer(), id);
    }

    private void change(Scope scope, UUID id, String name, @Nullable String value) {
        endpoints.update(scope.tenantId(), scope.requiredConsumer(), id, EndpointService.Changes.toHeader(name, value));
    }

    private String page(Scope scope, UUID id, String name, String value, @Nullable String error, Model model) {
        model.addAttribute("endpoint", endpoints.get(scope.tenantId(), scope.requiredConsumer(), id));
        model.addAttribute("consumer", consumers.get(scope.tenantId(), scope.requiredConsumer()));
        model.addAttribute("name", name);
        model.addAttribute("value", value);
        model.addAttribute("error", error);
        model.addAttribute("max", EndpointHeaders.MAX);
        model.addAttribute("maxLength", EndpointHeaders.MAX_VALUE_LENGTH);
        return "endpoint-headers";
    }
}
