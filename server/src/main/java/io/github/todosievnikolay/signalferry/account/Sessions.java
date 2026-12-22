package io.github.todosievnikolay.signalferry.account;

import java.util.UUID;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Component;

/** Ends sessions of a member on all nodes at once. */
@Component
class Sessions {

    private final FindByIndexNameSessionRepository<?> repository;

    Sessions(FindByIndexNameSessionRepository<?> repository) {
        this.repository = repository;
    }

    void endAll(UUID memberId) {
        endAllExcept(memberId, "");
    }

    void endAllExcept(UUID memberId, String sessionId) {
        repository.findByPrincipalName(memberId.toString()).keySet().stream()
                .filter(id -> !id.equals(sessionId))
                .forEach(repository::deleteById);
    }
}
